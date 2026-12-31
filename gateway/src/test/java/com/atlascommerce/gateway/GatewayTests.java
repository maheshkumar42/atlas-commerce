package com.atlascommerce.gateway;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** Uses real connections, because the details of HTTP are what a gateway can break. */
@SpringBootTest(
    webEnvironment = WebEnvironment.RANDOM_PORT,
    properties = {
      "spring.http.clients.read-timeout=1s",
      // There is no Redis here, so this also shows that the gateway works without it.
      "spring.data.redis.port=1"
    })
class GatewayTests {

  private static final FakeService CORE = new FakeService("core");
  private static final FakeService NOTIFICATIONS = new FakeService("notifications");
  private static final FakeService PAYMENTS = new FakeService("payments");
  private static final FakeService FULFILLMENT = new FakeService("fulfillment");
  private static final FakeService CATALOG = new FakeService("catalog");
  private static final FakeService INVENTORY = new FakeService("inventory");
  private static final FakeService IDENTITY = new FakeService("identity");

  private final HttpClient http = HttpClient.newHttpClient();

  @LocalServerPort private int port;

  @DynamicPropertySource
  static void services(DynamicPropertyRegistry properties) {
    properties.add("atlas.gateway.core-url", CORE::url);
    properties.add("atlas.gateway.notification-service-url", NOTIFICATIONS::url);
    properties.add("atlas.gateway.payment-service-url", PAYMENTS::url);
    properties.add("atlas.gateway.fulfillment-service-url", FULFILLMENT::url);
    properties.add("atlas.gateway.catalog-service-url", CATALOG::url);
    properties.add("atlas.gateway.inventory-service-url", INVENTORY::url);
    properties.add("atlas.gateway.identity-service-url", IDENTITY::url);
  }

  @ParameterizedTest
  @CsvSource({
    "/api/v1/orders?page=2&q=a%20b,                 core",
    "/api/v1/events/status,                         core",
    "/api/v1/notifications,                         notifications",
    "/api/v1/notifications?state=FAILED,            notifications",
    "/api/v1/services/notifications/events/status,  notifications",
    "/api/v1/notificationsettings,                  core",
    "/api/v1/payments?state=CAPTURED,               payments",
    "/api/v1/payments/1/refunds,                    payments",
    "/api/v1/payment-reconciliations,               payments",
    "/api/v1/services/payments/events/status,       payments",
    "/api/v1/reports/payments,                      core",
    "/api/v1/shipments?state=REQUESTED,             fulfillment",
    "/api/v1/shipments/1/pack,                      fulfillment",
    "/api/v1/services/fulfillment/audit-entries,    fulfillment",
    "/api/v1/orders/1/shipment,                     core",
    "/api/v1/reports/shipping,                      core",
    "/api/v1/products?q=shirt&sort=NAME,            catalog",
    "/api/v1/products/1/price,                      catalog",
    "/api/v1/categories,                            catalog",
    "/api/v1/services/catalog/audit-entries,        catalog",
    "/api/v1/warehouses/1/activate,                 inventory",
    "/api/v1/stock/SKU-1/movements?warehouseId=1,   inventory",
    "/api/v1/services/inventory/audit-entries,      inventory",
    "/api/v1/auth/login,                            identity",
    "/api/v1/users/me,                              identity",
    "/api/v1/services/identity/audit-entries,       identity",
    "/api/v1/promotions,                            core",
  })
  void findsTheRightService(String path, String service) throws Exception {
    assertThat(get(path).body()).isEqualTo(service);
    var received =
        switch (service) {
          case "core" -> CORE;
          case "payments" -> PAYMENTS;
          case "fulfillment" -> FULFILLMENT;
          case "catalog" -> CATALOG;
          case "inventory" -> INVENTORY;
          case "identity" -> IDENTITY;
          default -> NOTIFICATIONS;
        };
    assertThat(received.lastRequest().path()).isEqualTo(path);
  }

  @Test
  void passesOnTheWholeRequestAndAnswer() throws Exception {
    var request =
        HttpRequest.newBuilder(uri("/api/v1/orders/conflict"))
            .header("Authorization", "Bearer some-token")
            .header("X-Correlation-Id", "from-the-client")
            .method("PATCH", BodyPublishers.ofString("{\"a\":1}"))
            .build();

    var answer = http.send(request, BodyHandlers.ofString());

    assertThat(CORE.lastRequest())
        .isEqualTo(
            new FakeService.Request(
                "PATCH",
                "/api/v1/orders/conflict",
                "from-the-client",
                "Bearer some-token",
                "{\"a\":1}"));
    assertThat(answer.statusCode()).isEqualTo(409);
    assertThat(answer.headers().firstValue("ETag")).contains("\"7\"");
    assertThat(answer.headers().allValues("X-Correlation-Id")).containsExactly("from-the-client");
  }

  @Test
  void startsItsOwnTrace() throws Exception {
    String foreignTrace = "a".repeat(32);
    var request =
        HttpRequest.newBuilder(uri("/api/v1/orders"))
            .header("traceparent", "00-" + foreignTrace + "-" + "b".repeat(16) + "-01")
            .header("tracestate", "client=1")
            .header("baggage", "client=1")
            .build();

    http.send(request, BodyHandlers.ofString());

    assertThat(CORE.lastHeader("traceparent"))
        .matches("00-[0-9a-f]{32}-[0-9a-f]{16}-0[13]")
        .doesNotContain(foreignTrace);
    assertThat(CORE.lastHeader("tracestate")).isNull();
    assertThat(CORE.lastHeader("baggage")).isNull();
  }

  @Test
  void givesEveryRequestAnId() throws Exception {
    var answer = get("/api/v1/orders");

    assertThat(answer.headers().allValues("X-Correlation-Id"))
        .containsExactly(CORE.lastRequest().correlationId());
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "/internal/v1/customers/1/email",
        "/internal/v1/service-tokens",
        "/internal/v1/payments/1/capture",
        "/internal/v1/orders/1/shipment/release",
        "/internal/v1/products?sku=SKU-1",
        "/.well-known/jwks.json",
        "/actuator/env",
        "/actuator/metrics",
        "/actuator/prometheus",
        "/v3/api-docs/core",
        "/docs/unknown",
        "/api/v2/orders",
        "/",
      })
  void hidesEverythingElse(String path) throws Exception {
    int before = requests();

    assertThat(get(path).statusCode()).isEqualTo(404);
    assertThat(requests()).isEqualTo(before);
  }

  private static int requests() {
    return Stream.of(CORE, NOTIFICATIONS, PAYMENTS, FULFILLMENT, CATALOG, INVENTORY, IDENTITY)
        .mapToInt(FakeService::count)
        .sum();
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "/api/v1/../../internal/v1/service-tokens",
        "/api/v1/%2e%2e/%2E%2E/internal/v1/service-tokens",
        "/api/v1/..%2f..%2finternal/v1/service-tokens",
        "/api/v1/..;/..;/internal/v1/service-tokens",
        "/api/v1/%252e%252e/internal",
        "/api/v1//internal",
      })
  void rejectsTricksWithThePath(String path) throws Exception {
    int before = CORE.count();

    assertThat(sendRaw(path)).contains(" 400 ");
    assertThat(CORE.count()).isEqualTo(before);
  }

  @Test
  void explainsWhenAServiceIsSlowAndDoesNotTryAgain() throws Exception {
    int before = CORE.count();
    var request =
        HttpRequest.newBuilder(uri("/api/v1/slow")).POST(BodyPublishers.ofString("{}")).build();

    var answer = http.send(request, BodyHandlers.ofString());

    assertThat(answer.statusCode()).isEqualTo(504);
    assertThat(answer.body()).contains("may still be carried out").contains("correlationId");
    assertThat(CORE.count()).isEqualTo(before + 1);
  }

  @Test
  void showsTheDocumentationOfEachService() throws Exception {
    assertThat(get("/docs/core").body()).isEqualTo("core");
    assertThat(CORE.lastRequest().path()).isEqualTo("/v3/api-docs");
    assertThat(get("/docs/notification-service").body()).isEqualTo("notifications");
    assertThat(get("/v3/api-docs/swagger-config").body())
        .contains("/docs/core", "/docs/notification-service");
  }

  private URI uri(String path) {
    return URI.create("http://localhost:" + port + path);
  }

  private HttpResponse<String> get(String path) throws Exception {
    return http.send(HttpRequest.newBuilder(uri(path)).build(), BodyHandlers.ofString());
  }

  /** HTTP clients would clean up such a path. An attacker does not. */
  private String sendRaw(String path) throws IOException {
    try (var socket = new Socket("localhost", port)) {
      var request = "GET " + path + " HTTP/1.1\r\nHost: localhost\r\nConnection: close\r\n\r\n";
      socket.getOutputStream().write(request.getBytes());
      return new String(socket.getInputStream().readAllBytes()).lines().findFirst().orElse("");
    }
  }
}
