package com.atlascommerce.gateway;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse.BodyHandlers;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.StringRedisTemplate;

/** Whose requests we count if there is a proxy in front of the gateway. */
class ProxyTests {

  abstract static class Requests {

    @LocalServerPort private int port;
    @Autowired private StringRedisTemplate redis;

    void send(String forwardedFor) throws IOException, InterruptedException {
      var request =
          HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/v1/unknown"))
              .header("X-Forwarded-For", forwardedFor)
              .build();
      try (var client = HttpClient.newHttpClient()) {
        client.send(request, BodyHandlers.discarding());
      }
    }

    boolean counted(String address) {
      return !redis.keys("rate:api:" + address + ":*").isEmpty();
    }
  }

  @Nested
  @SpringBootTest(
      webEnvironment = WebEnvironment.RANDOM_PORT,
      properties = {"FORWARD_HEADERS=native", "TRUSTED_PROXIES=127\\.0\\.0\\.1"})
  @Import(RateLimitTests.Redis.class)
  class BehindATrustedProxy extends Requests {

    @Test
    void countsTheCustomerAndNotTheProxy() throws Exception {
      send("203.0.113.7");

      assertThat(counted("203.0.113.7")).isTrue();
      assertThat(counted("127.0.0.1")).isFalse();
    }

    @Test
    void ignoresWhatTheCustomerWroteItself() throws Exception {
      // Our proxy adds the address that it sees at the end.
      send("198.51.100.1, 203.0.113.8");

      assertThat(counted("203.0.113.8")).isTrue();
      assertThat(counted("198.51.100.1")).isFalse();
    }
  }

  @Nested
  @SpringBootTest(
      webEnvironment = WebEnvironment.RANDOM_PORT,
      properties = {"FORWARD_HEADERS=native", "TRUSTED_PROXIES=10\\.42\\.\\d+\\.\\d+"})
  @Import(RateLimitTests.Redis.class)
  class BehindAnUnknownProxy extends Requests {

    @Test
    void doesNotBelieveIt() throws Exception {
      send("203.0.113.9");

      assertThat(counted("203.0.113.9")).isFalse();
      assertThat(counted("127.0.0.1")).isTrue();
    }
  }

  @Nested
  @SpringBootTest(
      webEnvironment = WebEnvironment.RANDOM_PORT,
      // Spring Boot would otherwise switch this on by itself in Kubernetes.
      properties = "spring.main.cloud-platform=kubernetes")
  @Import(RateLimitTests.Redis.class)
  class WithoutAProxy extends Requests {

    @Test
    void believesNobody() throws Exception {
      send("203.0.113.10");

      assertThat(counted("203.0.113.10")).isFalse();
      assertThat(counted("127.0.0.1")).isTrue();
    }
  }
}
