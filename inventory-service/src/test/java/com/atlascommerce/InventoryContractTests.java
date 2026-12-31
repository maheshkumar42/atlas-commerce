package com.atlascommerce;

import static org.assertj.core.api.Assertions.assertThat;

import com.atlascommerce.inventory.StockReservations;
import com.atlascommerce.inventory.internal.application.StockService;
import com.atlascommerce.inventory.internal.application.WarehouseService;
import com.atlascommerce.inventory.internal.domain.StockChange;
import com.atlascommerce.platform.AuditLog;
import com.nimbusds.jose.jwk.RSAKey;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Protects those who call this service, and decides who may call it. */
@SpringBootTest
@AutoConfigureMockMvc
@Import(InventoryServiceTestConfiguration.class)
class InventoryContractTests {

  private static final UUID PERSON = new UUID(0, 4);

  @Autowired private MockMvcTester mvc;
  @Autowired private JsonMapper json;
  @Autowired private StockReservations reservations;
  @Autowired private StockService stock;
  @Autowired private WarehouseService warehouses;
  @Autowired private AuditLog audit;

  @Autowired
  @Qualifier("requestMappingHandlerMapping")
  private RequestMappingHandlerMapping endpoints;

  private final String unique = UUID.randomUUID().toString().substring(0, 13).toUpperCase();
  private final String sku = "SKU-" + unique;
  private final UUID order = UUID.randomUUID();
  private UUID warehouse;

  @BeforeEach
  void startWithFiveUnits() {
    warehouse = warehouses.create("W-" + unique, "Warehouse").id();
    receive(sku, 5);
  }

  @Test
  void holdsStockAsPromised() {
    var answer = body(send("stock-reservation", order));

    expectShape(answer, "stock-reservation");
    assertThat(answer.get("held").asBoolean()).isTrue();
    assertThat(answer.at("/reservation/orderId").asString()).isEqualTo(order.toString());
    assertThat(answer.at("/reservation/warehouseId").asString()).isEqualTo(warehouse.toString());
    assertThat(body(send("stock-reservation", order))).as("repeated").isEqualTo(answer);
    assertThat(units()).isEqualTo("5 2");
  }

  @Test
  void saysClearlyThatSomethingIsSoldOut() {
    send("stock-reservation", order);
    send("stock-reservation", UUID.randomUUID());

    var answer = body(send("stock-reservation-sold-out", UUID.randomUUID()));

    expectShape(answer, "stock-reservation-sold-out");
    assertThat(answer).isEqualTo(Contracts.http("stock-reservation-sold-out").get("answer"));
    assertThat(units()).isEqualTo("5 4");
  }

  @Test
  void finishesAReservationAsPromised() {
    UUID id = reserve();

    var found = body(send("reservation", id));
    expectShape(found, "reservation");
    assertThat(found.get("id").asString()).isEqualTo(id.toString());
    for (int i = 0; i < 2; i++) {
      var confirmed = body(send("reservation-confirmation", id));
      expectShape(confirmed, "reservation-confirmation");
      assertThat(confirmed.get("confirmed").asBoolean()).isTrue();
    }
    for (int i = 0; i < 2; i++) {
      assertThat(send("reservation-consumption", id)).hasStatus(204);
    }

    assertThat(units()).isEqualTo("3 0");
    assertThat(send("reservation-release", id)).as("already shipped").hasStatus(409);
    assertThat(units()).isEqualTo("3 0");
  }

  @Test
  void releasesAReservationAsPromised() {
    UUID id = reserve();

    for (int i = 0; i < 2; i++) {
      assertThat(send("reservation-release", id)).hasStatus(204);
    }

    assertThat(units()).isEqualTo("5 0");
    assertThat(body(send("reservation-confirmation", id)).get("confirmed").asBoolean()).isFalse();
    assertThat(send("reservation-consumption", id)).hasStatus(409);
    assertThat(units()).isEqualTo("5 0");
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "reservation",
        "reservation-confirmation",
        "reservation-release",
        "reservation-consumption"
      })
  void anUnknownReservationIsAnError(String contract) {
    assertThat(send(contract, UUID.randomUUID())).hasStatus(404);
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "{}",
        "{\"items\": []}",
        "{\"items\": [null]}",
        "{\"items\": [{\"sku\": \"SKU-1\", \"quantity\": 0}]}",
        "{\"items\": [{\"sku\": \"SKU-1\"}]}",
        "{\"items\": [{\"quantity\": 1}]}"
      })
  void refusesRequestsWithoutProperItems(String request) {
    assertThat(
            exchange(
                HttpMethod.PUT,
                "/internal/v1/orders/" + order + "/reservation",
                request,
                TestTokens.KEY,
                "stock:reserve"))
        .hasStatus(400);
  }

  @Test
  void returnsAllStockLevelsInSmallSteps() {
    for (int i = 1; i <= 4; i++) {
      receive(sku + "-" + i, i);
    }
    reserve();
    var skus = new ArrayList<String>();
    String after = "&afterSku=" + sku.substring(0, 16) + "&afterWarehouseId=" + new UUID(0, 0);

    JsonNode levels;
    do {
      var answer = body(levels("limit=2" + after));
      levels = answer.get("levels");
      if (!levels.isEmpty()) {
        expectShape(answer, "stock-levels");
        var last = levels.get(levels.size() - 1);
        after =
            "&afterSku=%s&afterWarehouseId=%s"
                .formatted(last.get("sku").asString(), last.get("warehouseId").asString());
      }
      for (var level : levels) {
        skus.add(level.get("sku").asString());
        if (level.get("sku").asString().equals(sku)) {
          assertThat(level.get("onHand").asInt()).isEqualTo(5);
          assertThat(level.get("reserved").asInt()).isEqualTo(2);
          assertThat(level.get("warehouseCode").asString()).isEqualTo("W-" + unique);
        }
      }
    } while (levels.size() == 2);

    assertThat(skus)
        .filteredOn(found -> found.startsWith(sku))
        .containsExactly(sku, sku + "-1", sku + "-2", sku + "-3", sku + "-4");
    assertThat(body(levels("limit=1")).get("levels").size()).as("from the start").isEqualTo(1);
    assertThat(levels("limit=1001")).hasStatus(400);
  }

  @Test
  void onlyServicesMayAsk() {
    String path = "/internal/v1/orders/" + order + "/reservation";
    String request = request("stock-reservation");

    for (String permission : List.of("stock:manage", "stock:read", "stock:copy")) {
      assertThat(exchange(HttpMethod.PUT, path, request, TestTokens.KEY, permission))
          .hasStatus(403);
    }
    assertThat(exchange(HttpMethod.PUT, path, request, TestTokens.newKey(), "stock:reserve"))
        .hasStatus(401);
    for (String permission : List.of("stock:manage", "stock:read", "stock:reserve")) {
      assertThat(
              exchange(
                  HttpMethod.GET,
                  "/internal/v1/stock-levels?limit=1",
                  "",
                  TestTokens.KEY,
                  permission))
          .hasStatus(403);
    }
    assertThat(units()).isEqualTo("5 0");
  }

  @Test
  void everyEndpointDeclaresWhoMayCallIt() {
    assertThat(endpoints.getHandlerMethods().values())
        .filteredOn(method -> method.getBeanType().getName().startsWith("com.atlascommerce"))
        .isNotEmpty()
        .allMatch(method ->
            method.hasMethodAnnotation(PreAuthorize.class)
                || AnnotatedElementUtils.hasAnnotation(method.getBeanType(), PreAuthorize.class));
  }

  @ParameterizedTest
  @CsvSource({
    "GET,  /warehouses,                       stock:read",
    "GET,  /warehouses/{id},                  stock:read",
    "POST, /warehouses,                       stock:manage",
    "PUT,  /warehouses/{id},                  stock:manage",
    "POST, /warehouses/{id}/activate,         stock:manage",
    "POST, /warehouses/{id}/deactivate,       stock:manage",
    "GET,  /stock/SKU-1,                      stock:read",
    "GET,  /stock/SKU-1/movements,            stock:read",
    "GET,  /stock/discrepancies,              stock:manage",
    "POST, /stock/SKU-1/rebuild,              stock:manage",
    "POST, /stock/receipts,                   stock:manage",
    "POST, /stock/adjustments,                stock:manage",
    "GET,  /services/inventory/events/status, events:manage",
    "GET,  /services/inventory/audit-entries, audit:read",
  })
  void peopleNeedTheRightPermission(String method, String path, String permission) {
    assertThat(status(method, path, permission)).isIn(200, 201, 404);
    String other = permission.equals("stock:read") ? "stock:manage" : "stock:read";
    assertThat(status(method, path, other)).isEqualTo(403);
    assertThat(status(method, path, "stock:reserve")).isEqualTo(403);
    assertThat(
            mvc.method(HttpMethod.valueOf(method))
                .uri("/api/v1" + path.replace("{id}", UUID.randomUUID().toString())))
        .hasStatus(401);
  }

  @Test
  void showsWhoChangedStockExactlyOnce() {
    String receipt =
        "{\"warehouseId\": \"%s\", \"sku\": \"%s\", \"quantity\": 7, \"reason\": \"Delivery\"}"
            .formatted(warehouse, sku);
    String key = UUID.randomUUID().toString();
    for (int i = 0; i < 2; i++) {
      assertThat(
              exchange(
                  HttpMethod.POST,
                  "/api/v1/stock/receipts",
                  receipt,
                  TestTokens.KEY,
                  "stock:manage",
                  key))
          .hasStatusOk();
    }

    assertThat(audit.find(PERSON.toString(), sku, Long.MAX_VALUE))
        .singleElement()
        .satisfies(entry -> {
          assertThat(entry.action()).isEqualTo("stock.received");
          assertThat(entry.details()).contains("+7", warehouse.toString());
          assertThat(entry.correlationId()).isNotBlank();
        });
  }

  private void receive(String sku, int quantity) {
    stock.change(
        new StockChange(
            UUID.randomUUID(), warehouse, sku, StockChange.Type.RECEIVED, quantity, "Test"));
  }

  private UUID reserve() {
    return reservations.reserve(order, Map.of(sku, 2)).orElseThrow().id();
  }

  /** Units on hand, and units reserved. */
  private String units() {
    return stock.get(sku).onHand() + " " + stock.get(sku).reserved();
  }

  private void expectShape(JsonNode answer, String contract) {
    assertThat(Contracts.shape(answer))
        .isEqualTo(Contracts.shape(Contracts.http(contract).get("answer")));
  }

  /** Sends exactly what the contract shows, only with other IDs and another product. */
  private MvcTestResult send(String contract, UUID id) {
    var example = Contracts.http(contract);
    return exchange(
        HttpMethod.valueOf(example.get("method").asString()),
        example.get("path").asString().replace("{id}", id.toString()),
        request(contract),
        TestTokens.KEY,
        example.get("permission").asString());
  }

  private String request(String contract) {
    var request = Contracts.http(contract).get("request");
    return request == null ? "" : request.toString().replace("SKU-1", sku);
  }

  private MvcTestResult levels(String parameters) {
    var example = Contracts.http("stock-levels");
    return exchange(
        HttpMethod.GET,
        example.get("path").asString() + "?" + parameters,
        "",
        TestTokens.KEY,
        example.get("permission").asString());
  }

  private int status(String method, String path, String permission) {
    String id = UUID.randomUUID().toString();
    String parameters = path.startsWith("/stock/SKU-1/") ? "?warehouseId=" + id : "";
    return exchange(
            HttpMethod.valueOf(method),
            "/api/v1" + path.replace("{id}", id) + parameters,
            """
            {"code": "%s", "name": "Test", "version": 0, "warehouseId": "%s", "sku": "SKU-1",
             "quantity": 1, "reason": "Test"}
            """
                .formatted(id.substring(0, 18).toUpperCase(), id),
            TestTokens.KEY,
            permission)
        .getResponse()
        .getStatus();
  }

  private JsonNode body(MvcTestResult result) {
    assertThat(result).hasStatusOk();
    return json.readTree(result.getResponse().getContentAsByteArray());
  }

  private MvcTestResult exchange(
      HttpMethod method, String path, String body, RSAKey key, String permission) {
    return exchange(method, path, body, key, permission, UUID.randomUUID().toString());
  }

  private MvcTestResult exchange(
      HttpMethod method,
      String path,
      String body,
      RSAKey key,
      String permission,
      String idempotencyKey) {
    String token =
        TestTokens.create(
            key, "atlas-commerce", PERSON.toString(), Duration.ofMinutes(5), permission);
    return mvc.method(method)
        .uri(path)
        .header("Authorization", "Bearer " + token)
        .header("Idempotency-Key", idempotencyKey)
        .contentType(MediaType.APPLICATION_JSON)
        .content(body)
        .exchange();
  }
}
