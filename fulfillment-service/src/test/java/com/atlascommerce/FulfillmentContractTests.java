package com.atlascommerce;

import static org.assertj.core.api.Assertions.assertThat;

import com.atlascommerce.fulfillment.ShipmentEvent;
import com.atlascommerce.fulfillment.Shipments;
import com.atlascommerce.fulfillment.internal.application.WarehouseWork;
import com.nimbusds.jose.jwk.RSAKey;
import java.time.Duration;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;
import tools.jackson.databind.json.JsonMapper;

/** Protects those who call this service or read its events, and decides who may call it. */
@SpringBootTest
@AutoConfigureMockMvc
@Import(FulfillmentServiceTestConfiguration.class)
class FulfillmentContractTests {

  private static final UUID ORDER = new UUID(0, 1);
  private static final UUID SHIPMENT = new UUID(0, 2);
  private static final UUID PERSON = new UUID(0, 4);

  @Autowired private MockMvcTester mvc;
  @Autowired private JsonMapper json;
  @Autowired private JdbcClient jdbc;
  @Autowired private Shipments shipments;
  @Autowired private WarehouseWork warehouse;

  @Autowired
  @Qualifier("requestMappingHandlerMapping")
  private RequestMappingHandlerMapping endpoints;

  private static Stream<ShipmentEvent> events() {
    return Stream.of(
        new ShipmentEvent.Packed(ORDER, SHIPMENT),
        new ShipmentEvent.Shipped(ORDER, SHIPMENT),
        new ShipmentEvent.Delivered(ORDER, SHIPMENT),
        new ShipmentEvent.DeliveryFailed(ORDER, SHIPMENT));
  }

  @ParameterizedTest
  @MethodSource("events")
  void eventsKeepTheirForm(ShipmentEvent event) {
    var contract = Contracts.event(event.type());

    // As text, so that the order of the fields and the form of the values count too.
    assertThat(json.readTree(json.writeValueAsString(event)).toString())
        .isEqualTo(contract.get("content").toString());
    assertThat(event.topic()).isEqualTo(contract.get("topic").asString());
    assertThat(event.key()).isEqualTo(ORDER);
  }

  @Test
  void everyEventHasAContract() {
    assertThat(events().map(Object::getClass))
        .containsExactlyInAnyOrder(ShipmentEvent.class.getPermittedSubclasses());
  }

  /** The requests for a parcel that never arrives. */
  @Test
  void answersAsPromised() {
    var order = UUID.randomUUID();
    assertThat(call("order-shipment", order)).hasStatus(404);
    assertThat(call("shipment-release", order)).hasStatus(404);
    assertThat(call("shipment-request", order)).hasStatus(204);
    assertThat(call("shipment-release", order)).as("it is not packed").hasStatus(409);
    UUID id = shipmentOf(order);
    var request = Contracts.http("shipment-request").get("request");
    var parcel = json.valueToTree(warehouse.get(id));
    assertThat(parcel.get("address")).isEqualTo(request.get("address"));
    assertThat(parcel.get("items")).isEqualTo(request.get("items"));
    assertThat(parcel.get("warehouseId")).isEqualTo(request.get("warehouseId"));

    warehouse.startPicking(id, UUID.randomUUID());
    warehouse.pack(id);
    assertThat(call("shipment-release", order)).hasStatus(204);
    assertThat(call("shipment-cancellation", order)).as("it is paid").hasStatus(409);
    warehouse.ship(id, "DHL", "TRACK-1");
    warehouse.failDelivery(id, "Nobody was home.");

    var tracking = call("order-shipment", order);
    assertThat(tracking).hasStatusOk();
    assertThat(Contracts.shape(json.readTree(tracking.getResponse().getContentAsByteArray())))
        .isEqualTo(Contracts.shape(Contracts.http("order-shipment").get("answer")));
  }

  @Test
  void cancelsAnOrderThatItDoesNotKnowYet() {
    var order = UUID.randomUUID();

    assertThat(call("shipment-cancellation", order)).hasStatus(204);
    assertThat(call("shipment-request", order)).hasStatus(204);

    assertThat(shipments.find(order).orElseThrow().state()).isEqualTo("CANCELLED");
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "{}",
        "{\"warehouseId\": \"00000000-0000-0000-0000-000000000003\", \"items\": []}",
      })
  void refusesIncompleteRequests(String body) {
    var order = UUID.randomUUID();
    var path = Contracts.http("shipment-request").get("path").asString();

    assertThat(
            exchange(
                HttpMethod.PUT,
                path.replace("{id}", order.toString()),
                body,
                TestTokens.KEY,
                "shipments:process"))
        .hasStatus(400);
    assertThat(shipments.find(order)).isEmpty();
  }

  @ParameterizedTest
  @ValueSource(
      strings = {"order-shipment", "shipment-request", "shipment-release", "shipment-cancellation"})
  void onlyServicesMayAsk(String name) {
    var order = UUID.randomUUID();
    String permission = Contracts.http(name).get("permission").asString();

    assertThat(call(name, order, TestTokens.KEY, "shipments:manage")).hasStatus(403);
    assertThat(call(name, order, TestTokens.newKey(), permission)).hasStatus(401);
    // Being able to read a parcel does not mean being able to stop it, and the other way round.
    String other = permission.equals("shipments:track") ? "shipments:process" : "shipments:track";
    assertThat(call(name, order, TestTokens.KEY, other)).hasStatus(403);
    assertThat(shipments.find(order)).isEmpty();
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
    "GET,  /shipments,                          shipments:manage",
    "GET,  /shipments/{id},                     shipments:manage",
    "POST, /shipments/{id}/pick,                shipments:manage",
    "POST, /shipments/{id}/pack,                shipments:manage",
    "POST, /shipments/{id}/ship,                shipments:manage",
    "POST, /shipments/{id}/notes,               shipments:manage",
    "POST, /shipments/{id}/deliver,             shipments:manage",
    "POST, /shipments/{id}/fail,                shipments:manage",
    "GET,  /services/fulfillment/events/status, events:manage",
    "GET,  /services/fulfillment/audit-entries, audit:read",
  })
  void peopleNeedTheRightPermission(String method, String path, String permission) {
    assertThat(status(method, path, permission)).isIn(200, 404);
    for (String other : new String[] {"shipments:process", "shipments:track", "orders:manage"}) {
      assertThat(status(method, path, other)).as(other).isEqualTo(403);
    }
  }

  private int status(String method, String path, String permission) {
    return exchange(
            HttpMethod.valueOf(method),
            "/api/v1" + path.replace("{id}", UUID.randomUUID().toString()),
            """
            {"carrier": "DHL", "trackingNumber": "TRACK-1", "note": "Test", "reason": "Test"}
            """,
            TestTokens.KEY,
            permission)
        .getResponse()
        .getStatus();
  }

  private UUID shipmentOf(UUID order) {
    return jdbc.sql("SELECT id FROM fulfillment.shipment WHERE order_id = ?")
        .param(order)
        .query(UUID.class)
        .single();
  }

  private MvcTestResult call(String name, UUID order) {
    return call(name, order, TestTokens.KEY, Contracts.http(name).get("permission").asString());
  }

  private MvcTestResult call(String name, UUID order, RSAKey key, String permission) {
    var contract = Contracts.http(name);
    var request = contract.get("request");
    return exchange(
        HttpMethod.valueOf(contract.get("method").asString()),
        contract.get("path").asString().replace("{id}", order.toString()),
        request == null ? "" : request.toString(),
        key,
        permission);
  }

  private MvcTestResult exchange(
      HttpMethod method, String path, String body, RSAKey key, String permission) {
    String token =
        TestTokens.create(
            key, "atlas-commerce", PERSON.toString(), Duration.ofMinutes(5), permission);
    return mvc.method(method)
        .uri(path)
        .header("Authorization", "Bearer " + token)
        .contentType(MediaType.APPLICATION_JSON)
        .content(body)
        .exchange();
  }
}
