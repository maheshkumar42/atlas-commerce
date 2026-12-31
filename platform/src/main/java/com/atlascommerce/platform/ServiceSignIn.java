package com.atlascommerce.platform;

import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.time.InstantSource;
import java.util.Set;
import java.util.concurrent.locks.ReentrantLock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpRequest;
import org.springframework.http.HttpStatus;
import org.springframework.http.client.ClientHttpRequestExecution;
import org.springframework.http.client.ClientHttpRequestInterceptor;
import org.springframework.http.client.ClientHttpResponse;
import org.springframework.web.client.HttpServerErrorException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;

/**
 * Adds an access token to each request.
 *
 * <p>It gets a new token when half of the time is over. If the identity service is down then, the
 * old token still works for some minutes, and nobody notices.
 */
class ServiceSignIn implements ClientHttpRequestInterceptor {

  private static final Logger log = LoggerFactory.getLogger(ServiceSignIn.class);
  private static final Duration SAFETY_MARGIN = Duration.ofMinutes(1);
  private static final Duration PAUSE_WITH_TOKEN = Duration.ofSeconds(30);
  private static final Duration PAUSE_WITHOUT_TOKEN = Duration.ofSeconds(1);

  private record SignInRequest(String service, String secret, Set<String> permissions) {}

  private record SignInAnswer(String accessToken, long expiresInSeconds) {}

  /**
   * @param askAgainAt not earlier, also after a failure. Otherwise, every request would wait for a
   *     service that is down.
   */
  private record Token(String value, Instant askAgainAt, Instant endsAt) {

    static final Token NONE = new Token(null, Instant.MIN, Instant.MIN);

    boolean isValid(Instant now) {
      return now.isBefore(endsAt);
    }

    boolean isEarly(Instant now) {
      return now.isBefore(askAgainAt);
    }
  }

  private final RestClient identity;
  private final IdentitySettings settings;
  private final Set<String> permissions;
  private final InstantSource clock;
  private final ReentrantLock renewing = new ReentrantLock();

  private volatile Token token = Token.NONE;

  ServiceSignIn(
      RestClient identity,
      IdentitySettings settings,
      Set<String> permissions,
      InstantSource clock) {
    this.identity = identity;
    this.settings = settings;
    this.permissions = permissions;
    this.clock = clock;
  }

  @Override
  public ClientHttpResponse intercept(
      HttpRequest request, byte[] body, ClientHttpRequestExecution execution) throws IOException {
    request.getHeaders().setBearerAuth(currentToken());
    var response = execution.execute(request, body);
    if (response.getStatusCode() == HttpStatus.UNAUTHORIZED) {
      // There may be a new key. This request fails, but the next one gets a new token.
      token = Token.NONE;
    }
    return response;
  }

  private String currentToken() {
    var current = token;
    var now = clock.instant();
    if (current.isValid(now)) {
      // One request renews the token. The others do not wait for it.
      if (current.isEarly(now) || !renewing.tryLock()) {
        return current.value();
      }
    } else {
      renewing.lock();
    }
    try {
      return renew();
    } finally {
      renewing.unlock();
    }
  }

  private String renew() {
    var old = token;
    var now = clock.instant();
    if (old.isEarly(now)) {
      // Another request was faster.
      if (old.isValid(now)) {
        return old.value();
      }
      throw new ResourceAccessException("The identity service did not answer a moment ago");
    }
    try {
      var answer =
          identity
              .post()
              .uri("/internal/v1/service-tokens")
              .body(new SignInRequest(settings.service(), settings.secret(), permissions))
              .retrieve()
              .requiredBody(SignInAnswer.class);
      var time = Duration.ofSeconds(answer.expiresInSeconds());
      token =
          new Token(
              answer.accessToken(),
              now.plus(time.dividedBy(2)),
              now.plus(time).minus(SAFETY_MARGIN));
      return answer.accessToken();
    } catch (ResourceAccessException | HttpServerErrorException e) {
      var pause = old.isValid(now) ? PAUSE_WITH_TOKEN : PAUSE_WITHOUT_TOKEN;
      token = new Token(old.value(), clock.instant().plus(pause), old.endsAt());
      if (!old.isValid(now)) {
        throw e;
      }
      log.warn("Cannot renew our access token yet: {}", e.getMessage());
      return old.value();
    }
  }
}
