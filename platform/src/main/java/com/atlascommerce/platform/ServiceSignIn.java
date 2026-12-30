package com.atlascommerce.platform;

import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import org.springframework.http.HttpRequest;
import org.springframework.http.HttpStatus;
import org.springframework.http.client.ClientHttpRequestExecution;
import org.springframework.http.client.ClientHttpRequestInterceptor;
import org.springframework.http.client.ClientHttpResponse;
import org.springframework.web.client.RestClient;

/** Adds an access token to each request, and gets a new one before the old one ends. */
class ServiceSignIn implements ClientHttpRequestInterceptor {

  private static final Duration SAFETY_MARGIN = Duration.ofMinutes(1);

  private record Token(String accessToken, long expiresInSeconds) {}

  private final RestClient core;
  private final CoreSettings settings;

  private String token;
  private Instant renewAt = Instant.MIN;

  ServiceSignIn(RestClient core, CoreSettings settings) {
    this.core = core;
    this.settings = settings;
  }

  @Override
  public ClientHttpResponse intercept(
      HttpRequest request, byte[] body, ClientHttpRequestExecution execution) throws IOException {
    request.getHeaders().setBearerAuth(currentToken());
    var response = execution.execute(request, body);
    if (response.getStatusCode() == HttpStatus.UNAUTHORIZED) {
      // The core may have a new key. This request fails, but the next one gets a new token.
      forgetToken();
    }
    return response;
  }

  private synchronized String currentToken() {
    if (Instant.now().isAfter(renewAt)) {
      var now = Instant.now();
      var fresh =
          core.post()
              .uri("/internal/v1/service-tokens")
              .body(Map.of("service", settings.service(), "secret", settings.secret()))
              .retrieve()
              .requiredBody(Token.class);
      token = fresh.accessToken();
      renewAt = now.plusSeconds(fresh.expiresInSeconds()).minus(SAFETY_MARGIN);
    }
    return token;
  }

  private synchronized void forgetToken() {
    renewAt = Instant.MIN;
  }
}
