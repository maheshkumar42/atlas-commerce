package com.atlascommerce.inventory.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatException;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;

import com.atlascommerce.Contracts;
import com.atlascommerce.TestProtections;
import com.atlascommerce.inventory.StockLevel;
import com.atlascommerce.inventory.StockReservation;
import com.atlascommerce.platform.ServiceClients;
import com.atlascommerce.platform.UnavailableException;
import com.sun.net.httpserver.HttpServer;
import io.micrometer.observation.ObservationRegistry;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.client.HttpClientErrorException;

/** Checks answers that a healthy inventory service never gives. */
class InventoryClientTests {

  private final UUID id = UUID.randomUUID();
  private final AtomicInteger requests = new AtomicInteger();
  private HttpServer server;
  private InventoryClient client;
  private final AtomicReference<String> request = new AtomicReference<>();
  private int status = 200;
  private String body = "";
  private int delay;

  @BeforeEach
  void start() throws IOException {
    server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
    server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
    server.createContext(
        "/",
        exchange -> {
          requests.incrementAndGet();
          pause(delay);
          request.set(exchange.getRequestMethod() + " " + exchange.getRequestURI());
          byte[] bytes = body.getBytes();
          exchange.getResponseHeaders().add("Content-Type", "application/json");
          exchange.sendResponseHeaders(status, bytes.length == 0 ? -1 : bytes.length);
          try (var output = exchange.getResponseBody()) {
            output.write(bytes);
          }
        });
    server.start();
    var url = URI.create("http://localhost:" + server.getAddress().getPort());
    client =
        new InventoryClient(
            url,
            Duration.ofMillis(500),
            new ServiceClients(ObservationRegistry.NOOP, TestProtections.OFF),
            permissions -> (request, body, execution) -> execution.execute(request, body));
  }

  @AfterEach
  void stop() {
    server.stop(0);
  }

  @ParameterizedTest
  @ValueSource(ints = {500, 502, 503, 504})
  void anErrorOfTheServiceIsNotSuccess(int error) {
    status = error;

    everyCall()
        .forEach(call -> assertThatExceptionOfType(UnavailableException.class).isThrownBy(call));
  }

  @Test
  void aSlowServiceIsNotSuccess() {
    delay = 2000;

    everyCall()
        .forEach(call -> assertThatExceptionOfType(UnavailableException.class).isThrownBy(call));
    assertThat(requests).as("never repeats by itself").hasValue(6);
  }

  @Test
  void aServiceThatIsDownIsNotSuccess() {
    server.stop(0);

    everyCall()
        .forEach(call -> assertThatExceptionOfType(UnavailableException.class).isThrownBy(call));
  }

  @ParameterizedTest
  @ValueSource(ints = {400, 401, 403, 404, 409})
  void aRefusalIsNotSuccess(int error) {
    status = error;

    everyCall()
        .forEach(
            call -> assertThatExceptionOfType(HttpClientErrorException.class).isThrownBy(call));
  }

  @Test
  void anEmptyAnswerIsNotSuccess() {
    assertThatIllegalStateException().isThrownBy(() -> client.reserve(id, Map.of("SKU-1", 2)));
    assertThatIllegalStateException().isThrownBy(() -> client.confirm(id));
    assertThatIllegalStateException().isThrownBy(() -> client.get(id));
    assertThatIllegalStateException().isThrownBy(() -> client.findNext(null, null, 10));
  }

  /** Otherwise, we would tell the customer that something is sold out. */
  @Test
  void heldStockWithoutAReservationIsNotSoldOut() {
    body = "{\"held\": true, \"reservation\": null}";

    assertThatIllegalStateException().isThrownBy(() -> client.reserve(id, Map.of("SKU-1", 2)));
  }

  /** The same for an answer that says nothing about the stock at all. */
  @Test
  void anAnswerWithoutHeldIsNotSoldOut() {
    body = "{}";

    assertThatException().isThrownBy(() -> client.reserve(id, Map.of("SKU-1", 2)));
  }

  @Test
  void readsWhatTheContractsPromise() {
    var reservation =
        new StockReservation(
            new UUID(0, 1), new UUID(0, 2), new UUID(0, 3), Instant.parse("2026-12-01T10:15:00Z"));

    promise("stock-reservation");
    assertThat(client.reserve(id, Map.of("SKU-1", 2))).contains(reservation);
    promise("stock-reservation-sold-out");
    assertThat(client.reserve(id, Map.of("SKU-1", 2))).isEmpty();
    promise("reservation");
    assertThat(client.get(id)).isEqualTo(reservation);
    promise("reservation-confirmation");
    assertThat(client.confirm(id)).isTrue();
    promise("stock-levels");
    assertThat(client.findNext(null, null, 10))
        .containsExactly(new StockLevel("SKU-1", new UUID(0, 3), "EAST", "East", 5, 2));
  }

  @Test
  void asksForTheNextStockLevels() {
    promise("stock-levels");

    client.findNext(null, null, 10);
    assertThat(request).hasValue("GET /internal/v1/stock-levels?limit=10");
    client.findNext("A&b", new UUID(0, 3), 10);
    assertThat(request)
        .hasValue(
            "GET /internal/v1/stock-levels?limit=10&afterSku=A%26b&afterWarehouseId="
                + new UUID(0, 3));
  }

  @Test
  void neverCallsTheServiceInsideATransaction() {
    TransactionSynchronizationManager.setActualTransactionActive(true);
    try {
      everyCall().forEach(call -> assertThatIllegalStateException().isThrownBy(call));
    } finally {
      TransactionSynchronizationManager.setActualTransactionActive(false);
    }
    assertThat(requests).hasValue(0);
  }

  private void promise(String contract) {
    body = Contracts.http(contract).get("answer").toString();
  }

  private List<ThrowingCallable> everyCall() {
    return List.of(
        () -> client.reserve(id, Map.of("SKU-1", 2)),
        () -> client.get(id),
        () -> client.confirm(id),
        () -> client.release(id),
        () -> client.consume(id),
        () -> client.findNext(null, null, 10));
  }

  private static void pause(int milliseconds) {
    try {
      Thread.sleep(milliseconds);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }
}
