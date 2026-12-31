package com.atlascommerce.catalog.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;

import com.atlascommerce.Contracts;
import com.atlascommerce.TestProtections;
import com.atlascommerce.catalog.CatalogProduct;
import com.atlascommerce.platform.Money;
import com.atlascommerce.platform.ServiceClients;
import com.atlascommerce.platform.UnavailableException;
import com.sun.net.httpserver.HttpServer;
import io.micrometer.observation.ObservationRegistry;
import java.io.IOException;
import java.math.BigDecimal;
import java.net.InetSocketAddress;
import java.net.URI;
import java.time.Duration;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.client.HttpClientErrorException;

/** Checks answers that a healthy catalog service never gives. */
class ProductClientTests {

  private final AtomicInteger requests = new AtomicInteger();
  private final AtomicReference<String> query = new AtomicReference<>();
  private HttpServer server;
  private ProductClient client;
  private int status = 200;
  private int delay;
  private String body = Contracts.http("products").get("answer").toString();

  @BeforeEach
  void start() throws IOException {
    server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
    server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
    server.createContext(
        "/",
        exchange -> {
          requests.incrementAndGet();
          query.set(exchange.getRequestURI().getRawQuery());
          pause(delay);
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
        new ProductClient(
            url,
            Duration.ofMillis(500),
            new ServiceClients(ObservationRegistry.NOOP, TestProtections.OFF),
            permissions -> (request, body, execution) -> execution.execute(request, body));
  }

  @AfterEach
  void stop() {
    server.stop(0);
  }

  @Test
  void readsWhatTheContractPromises() {
    assertThat(client.find(Set.of("SKU-1")))
        .containsOnlyKeys("SKU-1")
        .containsValue(
            new CatalogProduct("SKU-1", "Shirt", Money.usd(new BigDecimal("20.00")), true));
  }

  @ParameterizedTest
  @ValueSource(ints = {500, 502, 503, 504})
  void anErrorDoesNotMeanThatAProductIsGone(int error) {
    status = error;

    expectNoAnswer();
  }

  @Test
  void aSlowAnswerDoesNotMeanThatAProductIsGone() {
    delay = 2000;

    expectNoAnswer();
  }

  @Test
  void aServiceThatIsDownDoesNotMeanThatAProductIsGone() {
    server.stop(0);

    expectNoAnswer();
  }

  @ParameterizedTest
  @ValueSource(ints = {400, 401, 403, 404})
  void aRefusalDoesNotMeanThatAProductIsGone(int error) {
    status = error;

    assertThatExceptionOfType(HttpClientErrorException.class)
        .isThrownBy(() -> client.find(Set.of("SKU-1")));
  }

  @Test
  void anEmptyAnswerDoesNotMeanThatAProductIsGone() {
    body = "";

    assertThatIllegalStateException().isThrownBy(() -> client.find(Set.of("SKU-1")));
  }

  @Test
  void aSkuCannotChangeTheRequest() {
    client.find(Set.of("A&sku=B {x}/?#%"));

    assertThat(query).hasValue("sku=A%26sku%3DB%20%7Bx%7D%2F%3F%23%25");
  }

  @Test
  void anEmptyCartNeedsNoRequest() {
    assertThat(client.find(Set.of())).isEmpty();
    assertThat(requests).hasValue(0);
  }

  @Test
  void neverCallsTheServiceInsideATransaction() {
    TransactionSynchronizationManager.setActualTransactionActive(true);
    try {
      assertThatIllegalStateException().isThrownBy(() -> client.find(Set.of("SKU-1")));
      assertThatIllegalStateException().isThrownBy(() -> client.find(Set.of()));
    } finally {
      TransactionSynchronizationManager.setActualTransactionActive(false);
    }
    assertThat(requests).hasValue(0);
  }

  private void expectNoAnswer() {
    assertThatExceptionOfType(UnavailableException.class)
        .isThrownBy(() -> client.find(Set.of("SKU-1")));
  }

  private static void pause(int milliseconds) {
    try {
      Thread.sleep(milliseconds);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }
}
