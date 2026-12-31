package com.atlascommerce.fulfillment.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;

import com.atlascommerce.TestProtections;
import com.atlascommerce.fulfillment.DeliveryAddress;
import com.atlascommerce.fulfillment.ShipmentItem;
import com.atlascommerce.fulfillment.ShipmentRequest;
import com.atlascommerce.platform.ServiceClients;
import com.atlascommerce.platform.UnavailableException;
import com.sun.net.httpserver.HttpServer;
import io.micrometer.observation.ObservationRegistry;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.time.Duration;
import java.util.List;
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
import org.slf4j.MDC;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.client.HttpClientErrorException;

/** Checks answers that a healthy fulfillment service never gives. */
class ShipmentClientTests {

  private final UUID orderId = UUID.randomUUID();
  private final AtomicInteger requests = new AtomicInteger();
  private final AtomicReference<String> correlationId = new AtomicReference<>();
  private HttpServer server;
  private ShipmentClient client;
  private int status = 204;
  private int delay;

  @BeforeEach
  void start() throws IOException {
    server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
    server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
    server.createContext(
        "/",
        exchange -> {
          requests.incrementAndGet();
          correlationId.set(exchange.getRequestHeaders().getFirst("X-Correlation-Id"));
          pause(delay);
          exchange.sendResponseHeaders(status, -1);
          exchange.close();
        });
    server.start();
    var url = URI.create("http://localhost:" + server.getAddress().getPort());
    client =
        new ShipmentClient(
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
    assertThat(requests).as("never repeats by itself").hasValue(4);
  }

  @Test
  void aServiceThatIsDownIsNotSuccess() {
    server.stop(0);

    everyCall()
        .forEach(call -> assertThatExceptionOfType(UnavailableException.class).isThrownBy(call));
  }

  @ParameterizedTest
  @ValueSource(ints = {400, 401, 403, 409})
  void aRefusalIsNotSuccess(int error) {
    status = error;

    everyCall()
        .forEach(
            call -> assertThatExceptionOfType(HttpClientErrorException.class).isThrownBy(call));
  }

  @Test
  void onlyTheTrackingMayBeMissing() {
    status = 404;

    assertThat(client.find(orderId)).isEmpty();
    assertThatExceptionOfType(HttpClientErrorException.class)
        .isThrownBy(() -> client.release(orderId));
  }

  @Test
  void passesOnTheCorrelationId() {
    try (var ignored = MDC.putCloseable("correlationId", "from-the-customer")) {
      client.release(orderId);
    }

    assertThat(correlationId).hasValue("from-the-customer");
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

  private List<ThrowingCallable> everyCall() {
    var request =
        new ShipmentRequest(
            orderId,
            UUID.randomUUID(),
            List.of(new ShipmentItem("SKU-1", "Shirt", 2)),
            new DeliveryAddress("Ana Diaz", "1 Main St", null, "Austin", "TX", "78701", "US"));
    return List.of(
        () -> client.request(request),
        () -> client.release(orderId),
        () -> client.cancel(orderId),
        () -> client.find(orderId));
  }

  private static void pause(int milliseconds) {
    try {
      Thread.sleep(milliseconds);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }
}
