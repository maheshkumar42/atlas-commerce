package com.atlascommerce.inventory;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;

import com.atlascommerce.InventoryServiceTestConfiguration;
import com.jayway.jsonpath.JsonPath;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

@WithMockUser(authorities = {"stock:read", "stock:manage"})
@SpringBootTest
@AutoConfigureMockMvc
@Import(InventoryServiceTestConfiguration.class)
class StockApiTests {

  @Autowired private MockMvcTester mvc;
  @Autowired private JdbcClient jdbc;

  private String warehouseId;
  private String sku;

  @BeforeEach
  void createWarehouse() throws Exception {
    String unique = UUID.randomUUID().toString().substring(0, 13).toUpperCase();
    sku = "SKU-" + unique;
    String body = "{\"code\": \"WH-%s\", \"name\": \"Warehouse\"}".formatted(unique);
    var created =
        mvc.post()
            .uri("/api/v1/warehouses")
            .contentType(MediaType.APPLICATION_JSON)
            .content(body)
            .exchange();
    warehouseId = JsonPath.read(created.getResponse().getContentAsString(), "$.id");
  }

  @Test
  void receivesAndAdjustsStockAndRecordsBothInTheLedger() {
    assertThat(change("receipts", 10)).hasStatusOk();
    assertThat(change("adjustments", -3)).hasStatusOk();

    var stock = mvc.get().uri("/api/v1/stock/" + sku).exchange();
    assertThat(stock).bodyJson().extractingPath("$.available").isEqualTo(7);
    assertThat(stock).bodyJson().extractingPath("$.warehouses[0].onHand").isEqualTo(7);
    var ledger =
        mvc.get().uri("/api/v1/stock/" + sku + "/movements?warehouseId=" + warehouseId).exchange();
    assertThat(ledger)
        .bodyJson()
        .extractingPath("$[*].type")
        .asArray()
        .containsExactly("ADJUSTED", "RECEIVED");
    assertThat(ledger)
        .bodyJson()
        .extractingPath("$[*].onHandAfter")
        .asArray()
        .containsExactly(7, 10);
  }

  @Test
  void aRepeatedRequestChangesStockOnlyOnce() {
    UUID key = UUID.randomUUID();

    var first = change("receipts", 10, key);
    var repeated = change("receipts", 10, key);

    assertThat(first).hasStatusOk();
    assertThat(repeated).hasStatusOk();
    assertThat(body(repeated)).isEqualTo(body(first));
    assertLedgerMatchesStock(10);
  }

  @Test
  void rejectsAKeyThatWasUsedForAnotherRequest() {
    UUID key = UUID.randomUUID();
    change("receipts", 10, key);

    assertThat(change("receipts", 11, key)).hasStatus(HttpStatus.CONFLICT);
    assertLedgerMatchesStock(10);
  }

  @Test
  void aFailedChangeLeavesNoTrace() {
    change("receipts", 2);

    assertThat(change("adjustments", -3)).hasStatus(HttpStatus.CONFLICT);
    assertLedgerMatchesStock(2);
  }

  @Test
  void reservedUnitsCannotBeRemoved() {
    change("receipts", 5);
    jdbc.sql("UPDATE inventory.stock_item SET reserved = 4 WHERE sku = ?").param(sku).update();

    assertThat(change("adjustments", -2)).hasStatus(HttpStatus.CONFLICT);
    assertThat(change("adjustments", -1)).hasStatusOk();
  }

  @Test
  void anInactiveWarehouseReceivesNoStock() {
    mvc.post().uri("/api/v1/warehouses/" + warehouseId + "/deactivate").exchange();

    assertThat(change("receipts", 1)).hasStatus(HttpStatus.CONFLICT);
  }

  @Test
  void aWarehouseThatOpensAgainReceivesStock() {
    String warehouse = "/api/v1/warehouses/" + warehouseId;
    mvc.post().uri(warehouse + "/deactivate").exchange();

    var opened = mvc.post().uri(warehouse + "/activate").exchange();

    assertThat(opened).hasStatusOk().bodyJson().extractingPath("$.active").isEqualTo(true);
    assertThat(change("receipts", 1)).hasStatusOk();
  }

  @Test
  void wrongNumbersAreFoundAndRepairedFromTheLedger() {
    change("receipts", 10);
    jdbc.sql("UPDATE inventory.stock_item SET on_hand = 9 WHERE sku = ?").param(sku).update();
    assertThat(mvc.get().uri("/api/v1/stock/discrepancies")).bodyText().contains(sku);

    var rebuilt =
        mvc.post().uri("/api/v1/stock/" + sku + "/rebuild?warehouseId=" + warehouseId).exchange();

    assertThat(rebuilt).hasStatusOk().bodyJson().extractingPath("$.available").isEqualTo(10);
    assertThat(mvc.get().uri("/api/v1/stock/discrepancies")).bodyText().doesNotContain(sku);
    assertLedgerMatchesStock(10);
  }

  @Test
  void rejectsInvalidRequests() {
    assertThat(change("receipts", 0)).hasStatus(HttpStatus.BAD_REQUEST);
    assertThat(change("receipts", -1)).hasStatus(HttpStatus.BAD_REQUEST);
    assertThat(change("adjustments", 0)).hasStatus(HttpStatus.BAD_REQUEST);

    var withoutKey =
        mvc.post()
            .uri("/api/v1/stock/receipts")
            .contentType(MediaType.APPLICATION_JSON)
            .content(request(1))
            .exchange();
    assertThat(withoutKey).hasStatus(HttpStatus.BAD_REQUEST);

    warehouseId = UUID.randomUUID().toString();
    assertThat(change("receipts", 1)).hasStatus(HttpStatus.NOT_FOUND);
  }

  @Test
  void simultaneousReceiptsAreAllCounted() throws Exception {
    var statuses = inParallel(40, () -> change("receipts", 1).getResponse().getStatus());

    assertThat(statuses).hasSize(40).containsOnly(200);
    assertLedgerMatchesStock(40);
  }

  @Test
  void simultaneousRemovalsNeverGoBelowZero() throws Exception {
    change("receipts", 10);

    var statuses = inParallel(40, () -> change("adjustments", -1).getResponse().getStatus());

    assertThat(statuses).filteredOn(status -> status == 200).hasSize(10);
    assertThat(statuses).filteredOn(status -> status == 409).hasSize(30);
    assertLedgerMatchesStock(0);
  }

  @Test
  void simultaneousRetriesChangeStockOnlyOnce() throws Exception {
    UUID key = UUID.randomUUID();

    var statuses = inParallel(20, () -> change("receipts", 5, key).getResponse().getStatus());

    assertThat(statuses).containsOnly(200);
    assertLedgerMatchesStock(5);
  }

  @Test
  void theDatabaseProtectsTheLedgerAndTheTotals() {
    change("receipts", 5);

    for (String sql :
        List.of(
            "UPDATE inventory.stock_movement SET on_hand_change = 9 WHERE sku = ?",
            "DELETE FROM inventory.stock_movement WHERE sku = ?")) {
      assertThatExceptionOfType(DataAccessException.class)
          .isThrownBy(() -> jdbc.sql(sql).param(sku).update())
          .withMessageContaining("stock ledger cannot be changed");
    }
    assertThatExceptionOfType(DataIntegrityViolationException.class)
        .isThrownBy(() ->
            jdbc.sql("UPDATE inventory.stock_item SET on_hand = -1 WHERE sku = ?")
                .param(sku)
                .update());
  }

  private void assertLedgerMatchesStock(long expected) {
    long onHand =
        jdbc.sql("SELECT on_hand FROM inventory.stock_item WHERE sku = ?")
            .param(sku)
            .query(Long.class)
            .single();
    long ledger =
        jdbc.sql("SELECT sum(on_hand_change) FROM inventory.stock_movement WHERE sku = ?")
            .param(sku)
            .query(Long.class)
            .single();
    assertThat(onHand).isEqualTo(expected);
    assertThat(ledger).isEqualTo(expected);
  }

  private static <T> List<T> inParallel(int count, Callable<T> task) throws Exception {
    try (var executor = Executors.newFixedThreadPool(10)) {
      var results = new ArrayList<T>();
      for (Future<T> future : executor.invokeAll(Collections.nCopies(count, task))) {
        results.add(future.get());
      }
      return results;
    }
  }

  private MvcTestResult change(String kind, int quantity) {
    return change(kind, quantity, UUID.randomUUID());
  }

  private MvcTestResult change(String kind, int quantity, UUID key) {
    return mvc.post()
        .uri("/api/v1/stock/" + kind)
        .header("Idempotency-Key", key)
        .with(user("manager").authorities(new SimpleGrantedAuthority("stock:manage")))
        .contentType(MediaType.APPLICATION_JSON)
        .content(request(quantity))
        .exchange();
  }

  private String request(int quantity) {
    return """
    {"warehouseId": "%s", "sku": "%s", "quantity": %d, "reason": "Test"}
    """
        .formatted(warehouseId, sku, quantity);
  }

  private static String body(MvcTestResult result) {
    try {
      return result.getResponse().getContentAsString();
    } catch (java.io.UnsupportedEncodingException e) {
      throw new IllegalStateException(e);
    }
  }
}
