package com.atlascommerce.payments.internal.provider;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

import com.atlascommerce.payments.internal.application.PaymentProvider.Unknown;
import com.atlascommerce.platform.Money;
import com.atlascommerce.platform.ProtectionSettings;
import com.atlascommerce.platform.Protections;
import com.atlascommerce.platform.UnavailableException;
import com.sun.net.httpserver.HttpServer;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationHandler;
import io.micrometer.observation.ObservationRegistry;
import java.io.IOException;
import java.math.BigDecimal;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.http.client.observation.ClientRequestObservationContext;

/** Checks answers that the simulator never gives. */
class HttpPaymentProviderTests {

  private static final Protections NO_PROTECTION =
      new Protections(
          new ProtectionSettings(false, Duration.ofSeconds(10), 10, Duration.ofSeconds(10), 40),
          new SimpleMeterRegistry());

  private HttpServer server;
  private HttpPaymentProvider provider;

  @BeforeEach
  void start() throws IOException {
    server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
    server.start();
    var url = URI.create("http://localhost:" + server.getAddress().getPort());
    provider =
        new HttpPaymentProvider(
            new ProviderSettings(url, Duration.ofSeconds(3)),
            ObservationRegistry.NOOP,
            NO_PROTECTION);
  }

  @AfterEach
  void stop() {
    server.stop(0);
  }

  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      value = {
        "200 | {\"status\": \"SOMETHING_NEW\"}",
        "200 | {\"status\": \"APPROVED\"}",
        "200 | <html>Maintenance</html>",
        "400 | {\"status\": \"DECLINED\"}",
        "500 | {\"status\": \"DECLINED\"}",
      })
  void everythingExceptAClearAnswerIsUnknown(int status, String body) {
    answer(status, body);

    assertThat(authorize()).isEqualTo(new Unknown());
  }

  @Test
  void customersDoNotWaitForAProviderThatIsDown() {
    var settings =
        new ProtectionSettings(true, Duration.ofSeconds(10), 4, Duration.ofMinutes(1), 40);
    provider =
        new HttpPaymentProvider(
            new ProviderSettings(
                URI.create("http://localhost:" + server.getAddress().getPort()),
                Duration.ofSeconds(3)),
            ObservationRegistry.NOOP,
            new Protections(settings, new SimpleMeterRegistry()));
    answer(503, "{}");
    for (int i = 0; i < 4; i++) {
      authorize();
    }
    server.removeContext("/");
    answer(200, "{\"status\": \"APPROVED\", \"id\": \"auth_1\"}");

    assertThat(authorize()).as("we did not ask, so we never guess").isEqualTo(new Unknown());
  }

  @Test
  void refusesIncompleteRecords() {
    answer(200, "[{\"id\": \"auth_1\", \"amount\": 5, \"state\": \"HELD\"}]");

    assertThatExceptionOfType(UnavailableException.class)
        .isThrownBy(() -> provider.findChangedSince(Instant.now()));
  }

  @Test
  void theProviderDoesNotSeeOurTraces() {
    var received = new ArrayList<String>();
    server.createContext(
        "/",
        exchange -> {
          received.addAll(exchange.getRequestHeaders().keySet());
          exchange.sendResponseHeaders(500, -1);
          exchange.close();
        });
    var observations = ObservationRegistry.create();
    observations.observationConfig().observationHandler(new AddsTrace());
    var url = URI.create("http://localhost:" + server.getAddress().getPort());
    provider =
        new HttpPaymentProvider(
            new ProviderSettings(url, Duration.ofSeconds(3)), observations, NO_PROTECTION);

    authorize();

    assertThat(received)
        .contains("Added-by-tracing")
        .doesNotContain("Traceparent", "Tracestate", "X-correlation-id");
  }

  /** Does the same as tracing in the running service. */
  private static class AddsTrace implements ObservationHandler<ClientRequestObservationContext> {

    @Override
    public void onStart(ClientRequestObservationContext context) {
      var headers = context.getCarrier().getHeaders();
      headers.set("traceparent", "00-" + "a".repeat(32) + "-" + "b".repeat(16) + "-01");
      headers.set("tracestate", "atlas=1");
      headers.set("added-by-tracing", "yes");
    }

    @Override
    public boolean supportsContext(Observation.Context context) {
      return context instanceof ClientRequestObservationContext;
    }
  }

  @Test
  void aProviderThatIsDownIsNotARefusal() {
    server.stop(0);

    assertThat(authorize()).isEqualTo(new Unknown());
    assertThatExceptionOfType(UnavailableException.class)
        .isThrownBy(() -> provider.findChangedSince(Instant.now()));
  }

  private void answer(int status, String body) {
    server.createContext(
        "/",
        exchange -> {
          exchange.getResponseHeaders().set("Content-Type", "application/json");
          exchange.sendResponseHeaders(status, body.length());
          exchange.getResponseBody().write(body.getBytes());
          exchange.close();
        });
  }

  private Object authorize() {
    return provider.authorize(
        UUID.randomUUID(), UUID.randomUUID(), Money.usd(BigDecimal.TEN), "tok_approved");
  }
}
