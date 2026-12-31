package com.atlascommerce.platform;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

import com.atlascommerce.Contracts;
import com.atlascommerce.TestProtections;
import com.sun.net.httpserver.HttpServer;
import io.micrometer.observation.ObservationRegistry;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** The identity service gives tokens for 10 minutes here: "token-1", "token-2" and so on. */
class ServiceSignInTests {

  private final List<JsonNode> signIns = Collections.synchronizedList(new ArrayList<>());
  private final List<String> usedTokens = Collections.synchronizedList(new ArrayList<>());
  private volatile Instant now = Instant.parse("2026-12-01T10:00:00Z");
  private volatile int identityStatus = 200;
  private volatile int otherStatus = 200;
  private volatile CountDownLatch answerIdentity = new CountDownLatch(0);
  private HttpServer server;
  private RestClient client;

  @BeforeEach
  void start() throws IOException {
    server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
    server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
    server.createContext(
        "/internal/v1/service-tokens",
        exchange -> {
          signIns.add(JsonMapper.shared().readTree(exchange.getRequestBody().readAllBytes()));
          byte[] answer =
              "{\"accessToken\": \"token-%d\", \"expiresInSeconds\": 600}"
                  .formatted(signIns.size())
                  .getBytes();
          await(answerIdentity);
          exchange.getResponseHeaders().add("Content-Type", "application/json");
          exchange.sendResponseHeaders(identityStatus, answer.length);
          exchange.getResponseBody().write(answer);
          exchange.close();
        });
    server.createContext(
        "/other",
        exchange -> {
          usedTokens.add(exchange.getRequestHeaders().getFirst("Authorization"));
          exchange.sendResponseHeaders(otherStatus, -1);
          exchange.close();
        });
    server.start();
    var url = URI.create("http://localhost:" + server.getAddress().getPort());
    var settings = new IdentitySettings(url, "core", "secret", Duration.ofSeconds(5));
    var clients = new ServiceClients(ObservationRegistry.NOOP, TestProtections.OFF);
    var identity = clients.builder("identity-service", url, settings.timeout()).build();
    client =
        clients
            .builder("identity-service", url, settings.timeout())
            .requestInterceptor(
                new ServiceSignIn(identity, settings, Set.of("products:read"), () -> now))
            .build();
  }

  @AfterEach
  void stop() {
    answerIdentity.countDown();
    server.stop(0);
  }

  @Test
  void asksForNothingButWhatItNeeds() {
    call();

    assertThat(usedTokens).containsExactly("Bearer token-1");
    var request = signIns.getFirst();
    assertThat(Contracts.shape(request))
        .isEqualTo(Contracts.shape(Contracts.http("service-token-limited").get("request")));
    assertThat(request.get("permissions").valueStream().map(JsonNode::asString))
        .containsExactly("products:read");
  }

  @Test
  void renewsTheTokenWhenHalfOfTheTimeIsOver() {
    call();
    later(299);
    call();
    later(2);
    call();
    call();

    assertThat(usedTokens)
        .containsExactly("Bearer token-1", "Bearer token-1", "Bearer token-2", "Bearer token-2");
  }

  @Test
  void nobodyNoticesAShortOutage() {
    call();
    identityStatus = 503;
    later(301);
    call();
    call();
    assertThat(signIns).as("does not ask again at once").hasSize(2);
    later(31);
    call();
    assertThat(signIns).hasSize(3);
    assertThat(usedTokens).containsOnly("Bearer token-1");

    identityStatus = 200;
    later(31);
    call();
    assertThat(usedTokens).last().isEqualTo("Bearer token-4");
  }

  @Test
  void neverUsesATokenThatHasEnded() {
    call();
    identityStatus = 503;
    later(541);

    assertThatExceptionOfType(RestClientException.class).isThrownBy(this::call);
    assertThat(usedTokens).hasSize(1);
  }

  /** Otherwise, all requests would wait for the timeout, one after the other. */
  @Test
  void failsQuicklyAfterAFailure() {
    identityStatus = 503;
    assertThatExceptionOfType(RestClientException.class).isThrownBy(this::call);
    assertThatExceptionOfType(ResourceAccessException.class).isThrownBy(this::call);
    assertThat(signIns).hasSize(1);

    identityStatus = 200;
    later(2);
    call();
    assertThat(usedTokens).containsExactly("Bearer token-2");
  }

  @Test
  void requestsDoNotWaitWhileAnotherOneRenewsTheToken() throws Exception {
    call();
    later(301);
    answerIdentity = new CountDownLatch(1);
    try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
      var renewing = executor.submit(this::call);
      for (int i = 0; i < 300 && signIns.size() < 2; i++) {
        Thread.sleep(10);
      }
      assertThat(signIns).as("the renewal has started").hasSize(2);

      call();

      assertThat(usedTokens).containsExactly("Bearer token-1", "Bearer token-1");
      answerIdentity.countDown();
      renewing.get();
    }
    assertThat(usedTokens).last().isEqualTo("Bearer token-2");
  }

  @Test
  void getsANewTokenAfterTheKeyHasChanged() {
    call();
    otherStatus = 401;
    assertThatExceptionOfType(HttpClientErrorException.Unauthorized.class).isThrownBy(this::call);

    otherStatus = 200;
    call();

    assertThat(usedTokens).containsExactly("Bearer token-1", "Bearer token-1", "Bearer token-2");
  }

  @Test
  void aWrongSecretIsNotAnOutage() {
    identityStatus = 401;

    assertThatExceptionOfType(HttpClientErrorException.Unauthorized.class).isThrownBy(this::call);
  }

  private void later(int seconds) {
    now = now.plusSeconds(seconds);
  }

  private void call() {
    client.get().uri("/other").retrieve().toBodilessEntity();
  }

  private static void await(CountDownLatch latch) {
    try {
      latch.await();
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }
}
