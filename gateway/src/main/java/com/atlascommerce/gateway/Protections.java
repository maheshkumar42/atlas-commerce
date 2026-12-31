package com.atlascommerce.gateway;

import io.github.resilience4j.bulkhead.Bulkhead;
import io.github.resilience4j.bulkhead.BulkheadConfig;
import io.github.resilience4j.bulkhead.BulkheadRegistry;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.github.resilience4j.micrometer.tagged.TaggedBulkheadMetrics;
import io.github.resilience4j.micrometer.tagged.TaggedCircuitBreakerMetrics;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Duration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.servlet.function.HandlerFilterFunction;
import org.springframework.web.servlet.function.ServerResponse;

/**
 * One service that does not answer must not stop the others. So only a part of our threads can wait
 * for it, and after some failures, we do not call it for a while.
 *
 * <p>The services protect themselves in the same way, with a class of the same name.
 */
@Component
class Protections {

  private static final Logger log = LoggerFactory.getLogger(Protections.class);

  /** Tomcat has 200 threads. */
  private static final int WAITING_CALLS = 100;

  private static final int LAST_CALLS = 10;
  private static final Duration PAUSE = Duration.ofSeconds(10);

  /** We did not call the service. The client gets the same answer as if it were down. */
  static class NotCalledException extends ResourceAccessException {

    NotCalledException(String message) {
      super(message);
    }
  }

  private final CircuitBreakerRegistry breakers =
      CircuitBreakerRegistry.of(
          CircuitBreakerConfig.custom()
              .slidingWindowSize(LAST_CALLS)
              .minimumNumberOfCalls(LAST_CALLS)
              .failureRateThreshold(50)
              .waitDurationInOpenState(PAUSE)
              .permittedNumberOfCallsInHalfOpenState(3)
              .build());
  private final BulkheadRegistry bulkheads =
      BulkheadRegistry.of(BulkheadConfig.custom().maxConcurrentCalls(WAITING_CALLS).build());

  /** Only tests turn the circuit breakers off. */
  Protections(MeterRegistry metrics, @Value("${atlas.protection.enabled:true}") boolean enabled) {
    TaggedCircuitBreakerMetrics.ofCircuitBreakerRegistry(breakers).bindTo(metrics);
    TaggedBulkheadMetrics.ofBulkheadRegistry(bulkheads).bindTo(metrics);
    breakers.getEventPublisher().onEntryAdded(added -> prepare(added.getAddedEntry(), enabled));
  }

  CircuitBreaker breaker(String system) {
    return breakers.circuitBreaker(system);
  }

  HandlerFilterFunction<ServerResponse, ServerResponse> forCallsTo(String service) {
    CircuitBreaker breaker = breaker(service);
    Bulkhead bulkhead = bulkheads.bulkhead(service);
    return (request, next) -> {
      if (!bulkhead.tryAcquirePermission()) {
        throw new NotCalledException("Too many requests already wait for " + service);
      }
      try {
        if (!breaker.tryAcquirePermission()) {
          throw new NotCalledException(service + " did not answer the last requests");
        }
        long start = breaker.getCurrentTimestamp();
        try {
          ServerResponse response = next.handle(request);
          // Any answer will do. A 503 is often about only one of the things that a service does.
          breaker.onSuccess(breaker.getCurrentTimestamp() - start, breaker.getTimestampUnit());
          return response;
        } catch (ResourceAccessException e) {
          breaker.onError(breaker.getCurrentTimestamp() - start, breaker.getTimestampUnit(), e);
          throw e;
        } catch (Exception e) {
          breaker.releasePermission();
          throw e;
        }
      } finally {
        bulkhead.onComplete();
      }
    };
  }

  private static void prepare(CircuitBreaker breaker, boolean enabled) {
    if (!enabled) {
      breaker.transitionToDisabledState();
    }
    breaker
        .getEventPublisher()
        .onStateTransition(change ->
            log.warn(
                "Circuit breaker for {}: {}",
                change.getCircuitBreakerName(),
                change.getStateTransition()));
  }
}
