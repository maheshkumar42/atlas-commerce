package com.atlascommerce.platform;

import io.github.resilience4j.bulkhead.Bulkhead;
import io.github.resilience4j.bulkhead.BulkheadConfig;
import io.github.resilience4j.bulkhead.BulkheadRegistry;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig.SlidingWindowType;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.github.resilience4j.micrometer.tagged.TaggedBulkheadMetrics;
import io.github.resilience4j.micrometer.tagged.TaggedCircuitBreakerMetrics;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.http.client.ClientHttpRequestInterceptor;
import org.springframework.stereotype.Component;

/**
 * Has a circuit breaker for each copy of a system that we call. While the system does not answer,
 * the breaker is open: we do not call it, and our requests fail at once instead of waiting.
 */
@Component
@EnableConfigurationProperties(ProtectionSettings.class)
public class Protections {

  private static final Logger log = LoggerFactory.getLogger(Protections.class);

  /** So many calls test whether the system answers again. */
  private static final int TEST_CALLS = 3;

  private final CircuitBreakerRegistry breakers;
  private final BulkheadRegistry bulkheads;
  private final ServiceCopies copies;
  private final Map<String, Set<String>> known = new ConcurrentHashMap<>();
  private final boolean enabled;

  @Autowired
  public Protections(ProtectionSettings settings, MeterRegistry metrics) {
    this(settings, metrics, new ServiceCopies());
  }

  Protections(ProtectionSettings settings, MeterRegistry metrics, ServiceCopies copies) {
    this.copies = copies;
    this.enabled = settings.enabled();
    this.breakers =
        CircuitBreakerRegistry.of(
            CircuitBreakerConfig.custom()
                .slidingWindowType(SlidingWindowType.TIME_BASED)
                .slidingWindowSize(Math.toIntExact(settings.window().toSeconds()))
                .minimumNumberOfCalls(settings.minimumCalls())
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
    return new ProtectedCalls(system, copies, this);
  }

  CircuitBreaker breaker(String system) {
    return breakers.circuitBreaker(system);
  }

  /**
   * Copies come and go, and a new one gets a new address. Without this, we would always remember
   * the old ones, and the dashboard would show them as broken.
   */
  void forgetOthers(String system, List<String> names) {
    var current = Set.copyOf(names);
    if (current.equals(known.put(system, current))) {
      return;
    }
    breakers.getAllCircuitBreakers().stream()
        .map(CircuitBreaker::getName)
        .filter(name -> name.startsWith(system + " ") && !current.contains(name))
        .forEach(breakers::remove);
    bulkheads.getAllBulkheads().stream()
        .map(Bulkhead::getName)
        .filter(name -> name.startsWith(system + " ") && !current.contains(name))
        .forEach(bulkheads::remove);
  }

  Bulkhead bulkhead(String system) {
    return bulkheads.bulkhead(system);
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
