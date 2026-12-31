package com.atlascommerce.platform;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.micrometer.observation.ObservationRegistry;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpMethod;
import org.springframework.web.client.HttpServerErrorException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;

class ProtectedCallsTests {

  private static final Duration TIMEOUT = Duration.ofMillis(300);
  private static final Duration PAUSE = Duration.ofMillis(500);

  private interface Behavior {

    void answer(HttpExchange exchange) throws IOException, InterruptedException;
  }

  private static final Behavior WORKS = exchange -> exchange.sendResponseHeaders(200, -1);
  private static final Behavior CLOSES_CONNECTION = exchange -> {};
  private static final Behavior TOO_SLOW = exchange -> Thread.sleep(TIMEOUT.multipliedBy(3));

  private final AtomicInteger calls = new AtomicInteger();
  private final Protections protections =
      new Protections(
          new ProtectionSettings(true, Duration.ofSeconds(10), 4, PAUSE, 2),
          new SimpleMeterRegistry());
  private volatile Behavior behavior = WORKS;
  private HttpServer server;
  private RestClient client;

  @BeforeEach
  void startServer() throws IOException {
    server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
    server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
    server.createContext(
        "/",
        exchange -> {
          calls.incrementAndGet();
          try (exchange) {
            exchange.getRequestBody().readAllBytes();
            behavior.answer(exchange);
          } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
          }
        });
    server.start();
    client = client("http://localhost:" + server.getAddress().getPort());
  }

  @AfterEach
  void stopServer() {
    server.stop(0);
  }

  @Test
  void stopsCallingAndStartsAgain() throws Exception {
    behavior = TOO_SLOW;
    for (int i = 1; i <= 4; i++) {
      assertThatThrownBy(() -> call(HttpMethod.GET)).isInstanceOf(ResourceAccessException.class);
      assertThat(calls).as("a timeout is not repeated").hasValue(i);
    }

    behavior = WORKS;
    assertThatThrownBy(() -> call(HttpMethod.GET))
        .isInstanceOf(ResourceAccessException.class)
        .hasRootCauseInstanceOf(ProtectedCalls.NotCalledException.class);
    assertThat(calls).hasValue(4);

    Thread.sleep(PAUSE.plusMillis(100));
    for (int i = 0; i < 5; i++) {
      call(HttpMethod.GET);
    }
    assertThat(calls).hasValue(9);
  }

  @ParameterizedTest
  @ValueSource(ints = {502, 503, 504})
  void aSystemThatSaysItIsDownIsDown(int status) {
    behavior = exchange -> exchange.sendResponseHeaders(status, -1);
    for (int i = 0; i < 4; i++) {
      assertThatThrownBy(() -> call(HttpMethod.GET)).isInstanceOf(HttpServerErrorException.class);
    }

    assertThatThrownBy(() -> call(HttpMethod.GET)).isInstanceOf(ResourceAccessException.class);
    assertThat(calls).hasValue(4);
  }

  @Test
  void aBugDoesNotStopTheOthers() {
    behavior = exchange -> exchange.sendResponseHeaders(500, -1);
    for (int i = 0; i < 6; i++) {
      assertThatThrownBy(() -> call(HttpMethod.GET)).isInstanceOf(HttpServerErrorException.class);
    }
    assertThat(calls).hasValue(6);
  }

  @Test
  void anAnswerThatStopsInTheMiddleIsNoAnswer() {
    behavior =
        exchange -> {
          exchange.sendResponseHeaders(200, 100);
          exchange.getResponseBody().write('x');
          exchange.getResponseBody().flush();
          TOO_SLOW.answer(exchange);
        };

    assertThatThrownBy(() -> client.get().retrieve().body(String.class))
        .isInstanceOf(ResourceAccessException.class);
    assertThat(protections.breaker("test").getMetrics().getNumberOfFailedCalls()).isPositive();
  }

  /** Four failures in a row, but only a small part of all calls. */
  @Test
  void aShortHiccupDoesNotStopTheCalls() {
    for (int i = 0; i < 10; i++) {
      call(HttpMethod.GET);
    }
    behavior = exchange -> exchange.sendResponseHeaders(503, -1);
    for (int i = 0; i < 4; i++) {
      assertThatThrownBy(() -> call(HttpMethod.GET)).isInstanceOf(HttpServerErrorException.class);
    }

    behavior = WORKS;
    call(HttpMethod.GET);
  }

  @Test
  void aFailedSignInSaysNothingAboutTheSystem() {
    var withoutToken =
        client
            .mutate()
            .requestInterceptor((request, body, execution) -> {
              throw new ResourceAccessException("The identity service does not answer");
            })
            .build();
    for (int i = 0; i < 6; i++) {
      assertThatThrownBy(() -> withoutToken.get().retrieve().toBodilessEntity())
          .isInstanceOf(ResourceAccessException.class);
    }

    call(HttpMethod.GET);
  }

  @Test
  void repeatsOnlyWhatIsSafe() {
    behavior = CLOSES_CONNECTION;
    assertThatThrownBy(() -> call(HttpMethod.PATCH)).isInstanceOf(ResourceAccessException.class);
    assertThat(calls).as("it may have done the work").hasValue(1);

    behavior =
        exchange -> {
          if (calls.get() > 2) {
            WORKS.answer(exchange);
          }
        };
    call(HttpMethod.PUT);
    assertThat(calls).hasValue(3);
  }

  @Test
  void triesAgainIfNobodyListens() {
    server.stop(0);
    var attempts = protections.breaker("other").getMetrics();
    var other = client("http://localhost:1", "other");

    assertThatThrownBy(() -> other.post().retrieve().toBodilessEntity())
        .isInstanceOf(ResourceAccessException.class);
    assertThat(attempts.getNumberOfFailedCalls()).isEqualTo(2);
  }

  @Test
  void onlySomeRequestsCanWait() throws Exception {
    var started = new CountDownLatch(2);
    var finish = new CountDownLatch(1);
    behavior =
        exchange -> {
          started.countDown();
          finish.await();
          WORKS.answer(exchange);
        };
    var patient = client("http://localhost:" + server.getAddress().getPort(), "test", 5000);
    try (var customers = Executors.newVirtualThreadPerTaskExecutor()) {
      for (int i = 0; i < 2; i++) {
        customers.submit(() -> patient.get().retrieve().toBodilessEntity());
      }
      started.await();

      assertThatThrownBy(() -> call(HttpMethod.GET))
          .hasRootCauseInstanceOf(ProtectedCalls.NotCalledException.class);
      assertThat(calls).hasValue(2);
      finish.countDown();
    }

    behavior = WORKS;
    call(HttpMethod.GET);
  }

  private void call(HttpMethod method) {
    client.method(method).retrieve().toBodilessEntity();
  }

  private RestClient client(String url) {
    return client(url, "test");
  }

  private RestClient client(String url, String name) {
    return client(url, name, TIMEOUT.toMillis());
  }

  private RestClient client(String url, String name, long timeout) {
    return new ServiceClients(ObservationRegistry.NOOP, protections)
        .builder(name, URI.create(url), Duration.ofMillis(timeout))
        .build();
  }
}
