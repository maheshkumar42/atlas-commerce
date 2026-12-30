package com.atlascommerce.payments.internal.provider;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

import com.atlascommerce.payments.internal.application.PaymentProvider.Unknown;
import com.atlascommerce.platform.Money;
import com.atlascommerce.platform.UnavailableException;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.math.BigDecimal;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** Checks answers that the simulator never gives. */
class HttpPaymentProviderTests {

  private HttpServer server;
  private HttpPaymentProvider provider;

  @BeforeEach
  void start() throws IOException {
    server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
    server.start();
    var url = URI.create("http://localhost:" + server.getAddress().getPort());
    provider = new HttpPaymentProvider(new ProviderSettings(url, Duration.ofSeconds(3)));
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
  void refusesIncompleteRecords() {
    answer(200, "[{\"id\": \"auth_1\", \"amount\": 5, \"state\": \"HELD\"}]");

    assertThatExceptionOfType(UnavailableException.class)
        .isThrownBy(() -> provider.findChangedSince(Instant.now()));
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
