package com.atlascommerce;

import static org.assertj.core.api.Assertions.assertThat;

import com.atlascommerce.fulfillment.DeliveryAddress;
import com.atlascommerce.fulfillment.ShipmentItem;
import com.atlascommerce.fulfillment.ShipmentRequest;
import com.atlascommerce.fulfillment.Shipments;
import com.atlascommerce.fulfillment.internal.application.WarehouseWork;
import com.atlascommerce.identity.internal.application.UserService;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Protects the services that call the core. They test the same files in "contracts/http". */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class InternalApiTests {

  @Autowired private MockMvcTester mvc;
  @Autowired private UserService users;
  @Autowired private Shipments shipments;
  @Autowired private WarehouseWork warehouse;
  @Autowired private JdbcClient jdbc;
  @Autowired private JsonMapper json;

  @Test
  void answersAsPromised() {
    var signIn = Contracts.http("service-token");
    var signedIn = signIn(signIn.get("request").toString());
    assertSameShape(signedIn, signIn);
    String token = body(signedIn).get("accessToken").asString();

    String email = "user-" + UUID.randomUUID() + "@example.com";
    var customer = users.register(email, "correct horse battery").id();
    var emailContract = Contracts.http("customer-email");
    var foundEmail = get(emailContract, customer, token);
    assertSameShape(foundEmail, emailContract);
    assertThat(body(foundEmail).get("email").asString()).isEqualTo(email);

    var shipmentContract = Contracts.http("order-shipment");
    assertSameShape(get(shipmentContract, orderThatNeverArrived(), token), shipmentContract);
  }

  @ParameterizedTest
  @ValueSource(strings = {"customer-email", "order-shipment"})
  void needsExactlyTheRightPermission(String name) {
    var contract = Contracts.http(name);
    var id = UUID.randomUUID();

    assertThat(get(contract, id, tokenWith(contract.get("permission").asString())))
        .hasStatus(HttpStatus.NOT_FOUND);
    assertThat(
            get(
                contract,
                id,
                tokenWith("orders:place", "orders:manage", "shipments:manage", "users:manage")))
        .hasStatus(HttpStatus.FORBIDDEN);
    assertThat(mvc.get().uri(contract.get("path").asString(), id))
        .hasStatus(HttpStatus.UNAUTHORIZED);
  }

  @ParameterizedTest
  @CsvSource({
    "notification-service, wrong",
    "unknown-service,      test-only-secret",
    "NOTIFICATION_SERVICE, test-only-secret",
  })
  void rejectsWrongServices(String service, String secret) {
    assertThat(signIn("{\"service\": \"%s\", \"secret\": \"%s\"}".formatted(service, secret)))
        .hasStatus(HttpStatus.UNAUTHORIZED);
  }

  @Test
  void aServiceCannotActAsAManager() {
    String token =
        body(signIn(Contracts.http("service-token").get("request").toString()))
            .get("accessToken")
            .asString();

    for (String path : List.of("managed-orders", "shipments", "reports/sales", "audit-entries")) {
      assertThat(mvc.get().uri("/api/v1/" + path).header("Authorization", "Bearer " + token))
          .hasStatus(HttpStatus.FORBIDDEN);
    }
  }

  @Test
  void showsOnlyThePublicKey() {
    var key = body(mvc.get().uri("/.well-known/jwks.json").exchange()).get("keys").get(0);

    assertThat(key.propertyNames()).containsExactlyInAnyOrder("kty", "e", "n", "kid");
    assertThat(key.get("kid").asString()).isEqualTo(TestTokens.KEY.getKeyID());
  }

  private void assertSameShape(MvcTestResult result, JsonNode contract) {
    assertThat(result).hasStatusOk();
    assertThat(Contracts.shape(body(result))).isEqualTo(Contracts.shape(contract.get("answer")));
  }

  private UUID orderThatNeverArrived() {
    var orderId = UUID.randomUUID();
    shipments.request(
        new ShipmentRequest(
            orderId,
            UUID.randomUUID(),
            List.of(new ShipmentItem("SKU-1", "Shirt", 2)),
            new DeliveryAddress("Ana Diaz", "1 Main St", null, "Austin", "TX", "78701", "US")));
    UUID id =
        jdbc.sql("SELECT id FROM fulfillment.shipment WHERE order_id = ?")
            .param(orderId)
            .query(UUID.class)
            .single();
    warehouse.startPicking(id, UUID.randomUUID());
    warehouse.pack(id);
    shipments.release(orderId);
    warehouse.ship(id, "DHL", "TRACK-1");
    warehouse.failDelivery(id, "Nobody was home.");
    return orderId;
  }

  private static String tokenWith(String... permissions) {
    return TestTokens.create(
        TestTokens.KEY, "atlas-commerce", "test", Duration.ofMinutes(5), permissions);
  }

  private MvcTestResult signIn(String body) {
    return mvc.post()
        .uri(Contracts.http("service-token").get("path").asString())
        .contentType(MediaType.APPLICATION_JSON)
        .content(body)
        .exchange();
  }

  private MvcTestResult get(JsonNode contract, UUID id, String token) {
    return mvc.get()
        .uri(contract.get("path").asString(), id)
        .header("Authorization", "Bearer " + token)
        .exchange();
  }

  private JsonNode body(MvcTestResult result) {
    return json.readTree(result.getResponse().getContentAsByteArray());
  }
}
