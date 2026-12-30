package com.atlascommerce;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;

import com.atlascommerce.platform.AuditLog;
import com.jayway.jsonpath.JsonPath;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.support.TransactionTemplate;

@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class AuditLogTests {

  @Autowired private MockMvcTester mvc;
  @Autowired private AuditLog audit;
  @Autowired private JdbcClient jdbc;
  @Autowired private TransactionTemplate transaction;

  private final String manager = UUID.randomUUID().toString();
  private final String unique = UUID.randomUUID().toString().substring(0, 13).toUpperCase();

  @Test
  void showsWhoChangedStockExactlyOnce() throws Exception {
    String warehouse =
        read(post("/warehouses", "{\"code\": \"W-%1$s\", \"name\": \"Main\"}".formatted(unique)));
    String receipt =
        "{\"warehouseId\": \"%s\", \"sku\": \"%s\", \"quantity\": 5, \"reason\": \"Delivery\"}"
            .formatted(warehouse, unique);
    String key = UUID.randomUUID().toString();
    assertThat(post("/stock/receipts", receipt, key)).hasStatusOk();
    assertThat(post("/stock/receipts", receipt, key)).hasStatusOk();

    var entries = audit.find(manager, unique, Long.MAX_VALUE);

    assertThat(entries).hasSize(1);
    assertThat(entries.getFirst().action()).isEqualTo("stock.received");
    assertThat(entries.getFirst().details()).contains("+5", warehouse);
    assertThat(entries.getFirst().correlationId()).isNotBlank();
    assertThat(audit.find(manager, warehouse, Long.MAX_VALUE).getFirst().action())
        .isEqualTo("warehouse.created");
  }

  @Test
  void showsWhoChangedAPrice() throws Exception {
    String category = read(post("/categories", "{\"name\": \"Category %s\"}".formatted(unique)));
    String product =
        read(
            post(
                "/products",
                """
                {"sku": "%s", "name": "Shirt", "description": "", "price": 10, "categoryId": "%s"}
                """
                    .formatted(unique, category)));
    var changed =
        mvc.put()
            .uri("/api/v1/products/" + product + "/price")
            .with(user(manager).authorities(new SimpleGrantedAuthority("catalog:manage")))
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"price\": 12.50, \"version\": 0}")
            .exchange();
    assertThat(changed).hasStatusOk();

    var newest = audit.find(null, product, Long.MAX_VALUE).getFirst();

    assertThat(newest.actor()).isEqualTo(manager);
    assertThat(newest.details()).isEqualTo("From 10.00 to 12.50");
    assertThat(audit.find(null, product, newest.id()))
        .extracting("action")
        .containsExactly("product.created");
  }

  @Test
  void aFailedChangeLeavesNoEntry() {
    transaction.executeWithoutResult(status -> {
      audit.record("test.failed", unique, "");
      status.setRollbackOnly();
    });

    assertThat(audit.find(null, unique, Long.MAX_VALUE)).isEmpty();
    assertThatThrownBy(() -> audit.record("test.no-transaction", unique, ""))
        .isInstanceOf(IllegalTransactionStateException.class);
  }

  @Test
  void entriesCannotBeChangedOrDeleted() {
    transaction.executeWithoutResult(status -> audit.record("test.entry", unique, ""));

    for (String sql :
        new String[] {
          "UPDATE platform.audit_entry SET actor = 'someone else'",
          "DELETE FROM platform.audit_entry",
          "TRUNCATE platform.audit_entry"
        }) {
      assertThatThrownBy(() -> jdbc.sql(sql).update())
          .hasMessageContaining("audit log cannot be changed");
    }
  }

  @Test
  void administratorsCanReadIt() {
    transaction.executeWithoutResult(status -> audit.record("test.entry", unique, ""));

    var result =
        mvc.get()
            .uri("/api/v1/audit-entries?subject=" + unique)
            .with(user("admin").authorities(new SimpleGrantedAuthority("audit:read")))
            .exchange();

    assertThat(result).hasStatus(HttpStatus.OK);
    assertThat(result).bodyJson().extractingPath("$[0].actor").isEqualTo("system");
  }

  private MvcTestResult post(String path, String body) {
    return post(path, body, UUID.randomUUID().toString());
  }

  private MvcTestResult post(String path, String body, String idempotencyKey) {
    return mvc.post()
        .uri("/api/v1" + path)
        .header("Idempotency-Key", idempotencyKey)
        .with(
            user(manager)
                .authorities(
                    new SimpleGrantedAuthority("catalog:manage"),
                    new SimpleGrantedAuthority("stock:manage")))
        .contentType(MediaType.APPLICATION_JSON)
        .content(body)
        .exchange();
  }

  private static String read(MvcTestResult result) throws Exception {
    return JsonPath.read(result.getResponse().getContentAsString(), "$.id");
  }
}
