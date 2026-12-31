package com.atlascommerce.payments.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;

import com.atlascommerce.TestProtections;
import com.atlascommerce.payments.PaymentStatus;
import com.atlascommerce.platform.Money;
import com.atlascommerce.platform.ServiceClients;
import com.sun.net.httpserver.HttpServer;
import io.micrometer.observation.ObservationRegistry;
import java.io.IOException;
import java.math.BigDecimal;
import java.net.InetSocketAddress;
import java.net.URI;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.MDC;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClientException;

/** Checks answers that a healthy payment service never gives. */
class PaymentClientTests {

  private static final Money AMOUNT = Money.usd(new BigDecimal("49.10"));

  private final UUID orderId = UUID.randomUUID();
  private final AtomicInteger requests = new AtomicInteger();
  private final AtomicReference<String> correlationId = new AtomicReference<>();
  private HttpServer server;
  private PaymentClient client;
  private int status = 200;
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
        new PaymentClient(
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
  void anErrorOfTheServiceIsNotARefusal(int error) {
    status = error;

    expectUnknown();
  }

  @Test
  void aSlowServiceIsNotARefusal() {
    delay = 2000;

    expectUnknown();
    assertThat(requests).as("never repeats by itself").hasValue(3);
  }

  @Test
  void aServiceThatIsDownIsNotARefusal() {
    server.stop(0);

    expectUnknown();
  }

  @ParameterizedTest
  @ValueSource(ints = {400, 401, 403, 404, 409})
  void neverGuessesWhenItsRequestIsRefused(int error) {
    status = error;

    assertThatExceptionOfType(HttpClientErrorException.class)
        .isThrownBy(() -> client.authorize(orderId, AMOUNT, "tok_approved"));
    assertThatExceptionOfType(HttpClientErrorException.class)
        .isThrownBy(() -> client.cancel(orderId, AMOUNT));
  }

  @Test
  void aFailedRefundIsNotForgotten() {
    status = 503;

    assertThatExceptionOfType(RestClientException.class)
        .isThrownBy(() -> client.refundRest(orderId, "Test"));
  }

  @Test
  void passesOnTheCorrelationId() {
    try (var ignored = MDC.putCloseable("correlationId", "from-the-customer")) {
      status = 204;
      client.refundRest(orderId, "Test");
    }

    assertThat(correlationId).hasValue("from-the-customer");
  }

  @Test
  void neverCallsTheServiceInsideATransaction() {
    TransactionSynchronizationManager.setActualTransactionActive(true);
    try {
      assertThatIllegalStateException()
          .isThrownBy(() -> client.authorize(orderId, AMOUNT, "tok_approved"));
      assertThatIllegalStateException().isThrownBy(() -> client.refundRest(orderId, "Test"));
    } finally {
      TransactionSynchronizationManager.setActualTransactionActive(false);
    }
    assertThat(requests).hasValue(0);
  }

  private void expectUnknown() {
    assertThat(client.authorize(orderId, AMOUNT, "tok_approved")).isEqualTo(PaymentStatus.UNKNOWN);
    assertThat(client.capture(orderId, UUID.randomUUID())).isEqualTo(PaymentStatus.UNKNOWN);
    assertThat(client.cancel(orderId, AMOUNT)).isFalse();
  }

  private static void pause(int milliseconds) {
    try {
      Thread.sleep(milliseconds);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }
}
