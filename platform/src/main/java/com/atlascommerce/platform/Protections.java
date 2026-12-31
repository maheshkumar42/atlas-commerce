package com.atlascommerce.platform;

import io.github.resilience4j.bulkhead.BulkheadConfig;
import io.github.resilience4j.bulkhead.BulkheadRegistry;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.github.resilience4j.micrometer.tagged.TaggedBulkheadMetrics;
import io.github.resilience4j.micrometer.tagged.TaggedCircuitBreakerMetrics;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.http.client.ClientHttpRequestInterceptor;
import org.springframework.stereotype.Component;

/**
 * Has one circuit breaker for each system that we call. While the system does not answer, the
 * breaker is open: we do not call it, and our requests fail at once instead of waiting.
 */
@Component
@EnableConfigurationProperties(ProtectionSettings.class)
public class Protections {

  private static final Logger log = LoggerFactory.getLogger(Protections.class);

  /** So many calls test whether the system answers again. */
  private static final int TEST_CALLS = 3;

  private final CircuitBreakerRegistry breakers;
  private final BulkheadRegistry bulkheads;
  private final boolean enabled;

  public Protections(ProtectionSettings settings, MeterRegistry metrics) {
    this.enabled = settings.enabled();
    this.breakers =
        CircuitBreakerRegistry.of(
            CircuitBreakerConfig.custom()
                .slidingWindowSize(settings.lastCalls())
                .minimumNumberOfCalls(settings.lastCalls())
                .failureRateThreshold(50)
                .waitDurationInOpenState(settings.pause())
                .permittedNumberOfCallsInHalfOpenState(TEST_CALLS)
                .build());
    this.bulkheads =
        BulkheadRegistry.of(
            BulkheadConfig.custom().maxConcurrentCalls(settings.waitingCalls()).build());
    TaggedCircuitBreakerMetrics.ofCircuitBreakerRegistry(breakers).bindTo(metrics);
    TaggedBulkheadMetrics.ofBulkheadRegistry(bulkheads).bindTo(metrics);
    breakers.getEventPublisher().onEntryAdded(added -> prepare(added.getAddedEntry()));
  }

  /** The same name always has the same breaker, however many clients use it. */
  public ClientHttpRequestInterceptor forCallsTo(String system) {
    return new ProtectedCalls(breaker(system), bulkheads.bulkhead(system));
  }

  CircuitBreaker breaker(String system) {
    return breakers.circuitBreaker(system);
  }

  private void prepare(CircuitBreaker breaker) {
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
