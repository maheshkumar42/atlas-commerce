package com.atlascommerce.gateway;

import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.servlet.HandlerExceptionResolver;

/**
 * Limits how many requests one IP address can send per minute.
 *
 * <p>The counters are in Redis, so the limit is shared by all gateways. If Redis fails, requests
 * are allowed, because a broken counter must not stop the shop.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 2)
class RateLimitFilter extends OncePerRequestFilter {

  private static final Logger log = LoggerFactory.getLogger(RateLimitFilter.class);

  /** Counts and sets the expiry in one step, so a counter can never stay forever. */
  private static final RedisScript<Long> COUNT =
      RedisScript.of(
          """
          local count = redis.call('INCR', KEYS[1])
          if count == 1 then redis.call('EXPIRE', KEYS[1], 60) end
          return count
          """,
          Long.class);

  static class TooManyRequestsException extends RuntimeException {

    private final transient Duration retryAfter;

    TooManyRequestsException(Duration retryAfter) {
      this.retryAfter = retryAfter;
    }

    Duration retryAfter() {
      return retryAfter;
    }
  }

  private final StringRedisTemplate redis;
  private final HandlerExceptionResolver errors;
  private final CircuitBreaker breaker;
  private final int requestsPerMinute;
  private final int authRequestsPerMinute;

  RateLimitFilter(
      StringRedisTemplate redis,
      @Qualifier("handlerExceptionResolver") HandlerExceptionResolver errors,
      Protections protections,
      @Value("${atlas.rate-limit.requests-per-minute}") int requestsPerMinute,
      @Value("${atlas.rate-limit.auth-requests-per-minute}") int authRequestsPerMinute) {
    this.redis = redis;
    this.errors = errors;
    this.breaker = protections.breaker("redis");
    this.requestsPerMinute = requestsPerMinute;
    this.authRequestsPerMinute = authRequestsPerMinute;
  }

  @Override
  protected boolean shouldNotFilter(HttpServletRequest request) {
    return !request.getRequestURI().startsWith("/api/");
  }

  @Override
  protected void doFilterInternal(
      HttpServletRequest request, HttpServletResponse response, FilterChain chain)
      throws ServletException, IOException {
    // Login and similar endpoints are the ones attackers try, and they are slow on purpose.
    boolean auth = request.getRequestURI().startsWith("/api/v1/auth/");
    int limit = auth ? authRequestsPerMinute : requestsPerMinute;
    long now = Instant.now().getEpochSecond();
    String key = "rate:" + (auth ? "auth:" : "api:") + request.getRemoteAddr() + ":" + now / 60;

    if (count(key) > limit) {
      var retryAfter = Duration.ofSeconds(60 - now % 60);
      errors.resolveException(request, response, null, new TooManyRequestsException(retryAfter));
      return;
    }
    chain.doFilter(request, response);
  }

  private long count(String key) {
    try {
      // While Redis is down, requests do not wait for it.
      return breaker.executeSupplier(() -> redis.execute(COUNT, List.of(key)));
    } catch (CallNotPermittedException e) {
      return 0;
    } catch (DataAccessException e) {
      log.warn("Rate limiting is off, because Redis failed: {}", e.getMessage());
      return 0;
    }
  }
}
