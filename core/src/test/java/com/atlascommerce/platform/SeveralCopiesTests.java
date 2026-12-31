package com.atlascommerce.platform;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sun.net.httpserver.HttpServer;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.micrometer.observation.ObservationRegistry;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;

/** Two copies of one service. The first one breaks. */
class SeveralCopiesTests {

  private static final Duration TIMEOUT = Duration.ofMillis(300);

  private static class Copy {

    final AtomicInteger calls = new AtomicInteger();
    final HttpServer server;
    volatile boolean frozen;

    Copy() throws IOException {
      server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
      server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
      server.createContext(
          "/",
          exchange -> {
            calls.incrementAndGet();
            try (exchange) {
              while (frozen) {
                Thread.sleep(10);
              }
              exchange.sendResponseHeaders(200, -1);
            } catch (InterruptedException e) {
              Thread.currentThread().interrupt();
            }
          });
      server.start();
    }

    URI address() {
      return URI.create("http://localhost:" + server.getAddress().getPort() + "/");
    }
  }

  private Copy first;
  private Copy second;
  private RestClient client;
  private RestClient patientClient;
  private List<URI> addresses;
  private final SimpleMeterRegistry metrics = new SimpleMeterRegistry();

  @BeforeEach
  void start() throws IOException {
    first = new Copy();
    second = new Copy();
    addresses = List.of(first.address(), second.address());
    // Always in the same order, which is the worst case.
    var copies =
        new ServiceCopies() {

          @Override
          List<URI> of(URI address) {
            return addresses;
          }
        };
    var protections =
        new Protections(
            new ProtectionSettings(true, Duration.ofSeconds(10), 4, Duration.ofMinutes(1), 40),
            metrics,
            copies);
    var clients = new ServiceClients(ObservationRegistry.NOOP, protections);
    client = clients.builder("service", URI.create("http://service"), TIMEOUT).build();
    patientClient =
        clients.builder("service", URI.create("http://service"), Duration.ofMinutes(1)).build();
  }

  @AfterEach
  void stop() {
    first.frozen = false;
    first.server.stop(0);
    second.server.stop(0);
  }

  @Test
  void nobodyNoticesACopyThatHasStopped() {
    first.server.stop(0);

    for (int i = 0; i < 20; i++) {
      call();
    }

    assertThat(second.calls).hasValue(20);
  }

  @Test
  void aFrozenCopySoonGetsNoCalls() {
    first.frozen = true;
    for (int i = 0; i < 4; i++) {
      assertThatThrownBy(this::call).isInstanceOf(ResourceAccessException.class);
    }

    for (int i = 0; i < 10; i++) {
      call();
    }

    assertThat(first.calls).hasValue(4);
    assertThat(second.calls).as("nothing was repeated after a timeout").hasValue(10);
  }

  /** Before the first timeout, so no circuit breaker knows about it yet. */
  @Test
  void aSlowCopyGetsLessWork() throws Exception {
    first.frozen = true;
    try (var customer = Executors.newVirtualThreadPerTaskExecutor()) {
      var waiting = customer.submit(() -> patientClient.post().retrieve().toBodilessEntity());
      while (first.calls.get() == 0) {
        Thread.sleep(5);
      }
      for (int i = 0; i < 5; i++) {
        call();
      }

      assertThat(waiting.isDone()).isFalse();
      assertThat(first.calls).hasValue(1);
      assertThat(second.calls).hasValue(5);
      first.frozen = false;
    }
  }

  /** A container that is replaced gets a new address. */
  @Test
  void forgetsCopiesThatNoLongerExist() {
    first.server.stop(0);
    for (int i = 0; i < 6; i++) {
      call();
    }
    assertThat(openBreakers()).isEqualTo(1);

    addresses = List.of(second.address(), URI.create("http://127.0.0.1:1/"));
    call();

    assertThat(openBreakers()).isZero();
  }

  private double openBreakers() {
    return metrics.find("resilience4j.circuitbreaker.state").tag("state", "open").gauges().stream()
        .mapToDouble(gauge -> gauge.value())
        .sum();
  }

  @Test
  void failsIfAllCopiesAreGone() {
    first.server.stop(0);
    second.server.stop(0);

    for (int i = 0; i < 6; i++) {
      assertThatThrownBy(this::call).isInstanceOf(ResourceAccessException.class);
    }
  }

  private void call() {
    client.post().retrieve().toBodilessEntity();
  }
}
