package com.atlascommerce.gateway;

import static java.util.Comparator.comparingInt;
import static org.springframework.cloud.gateway.server.mvc.filter.BeforeFilterFunctions.uri;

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
import java.net.ConnectException;
import java.net.URI;
import java.net.http.HttpConnectTimeoutException;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.servlet.function.HandlerFilterFunction;
import org.springframework.web.servlet.function.HandlerFunction;
import org.springframework.web.servlet.function.ServerRequest;
import org.springframework.web.servlet.function.ServerResponse;

/**
 * Shares the requests among all copies of a service. A copy that does not answer gets none for a
 * while, and one service that does not answer must not stop the others. So only a part of our
 * threads can wait for it, and after some failures, we do not call it for a while.
 *
 * <p>The services protect themselves in the same way, with a class of the same name.
 */
@Component
class Protections {

  private static final Logger log = LoggerFactory.getLogger(Protections.class);

  /** For each copy of a service. Tomcat has 200 threads. */
  private static final int WAITING_CALLS = 100;

  /** The second one goes to another copy. */
  private static final int ATTEMPTS = 2;

  /** Longer than a short hiccup, during which many calls can fail at once. */
  private static final int WINDOW_SECONDS = 10;

  private static final int MINIMUM_CALLS = 5;
  private static final Duration PAUSE = Duration.ofSeconds(5);

  /** We did not call the service. The client gets the same answer as if it were down. */
  static class NotCalledException extends ResourceAccessException {

    NotCalledException(String message) {
      super(message);
    }
  }

  private final CircuitBreakerRegistry breakers =
      CircuitBreakerRegistry.of(
          CircuitBreakerConfig.custom()
              .slidingWindowType(SlidingWindowType.TIME_BASED)
              .slidingWindowSize(WINDOW_SECONDS)
              .minimumNumberOfCalls(MINIMUM_CALLS)
              .failureRateThreshold(50)
              .waitDurationInOpenState(PAUSE)
              .permittedNumberOfCallsInHalfOpenState(3)
              .build());
  private final BulkheadRegistry bulkheads =
      BulkheadRegistry.of(BulkheadConfig.custom().maxConcurrentCalls(WAITING_CALLS).build());

  private final ServiceCopies copies;
  private final Map<String, Set<String>> known = new ConcurrentHashMap<>();

  /** Only tests turn the circuit breakers off. */
  Protections(
      MeterRegistry metrics,
      ServiceCopies copies,
      @Value("${atlas.protection.enabled:true}") boolean enabled) {
    this.copies = copies;
    TaggedCircuitBreakerMetrics.ofCircuitBreakerRegistry(breakers).bindTo(metrics);
    TaggedBulkheadMetrics.ofBulkheadRegistry(bulkheads).bindTo(metrics);
    breakers.getEventPublisher().onEntryAdded(added -> prepare(added.getAddedEntry(), enabled));
  }

  CircuitBreaker breaker(String system) {
    return breakers.circuitBreaker(system);
  }

  /** Chooses the copy of the service, so the route needs no address. */
  HandlerFilterFunction<ServerResponse, ServerResponse> forCallsTo(String service, URI address) {
    return (request, next) -> {
      var found = copies.of(address);
      forgetOthers(
          service,
          found.size() == 1 ? List.of() : found.stream().map(copy -> name(service, copy)).toList());
      ResourceAccessException problem = null;
      int attempts = 0;
      for (URI copy : leastBusyFirst(service, found)) {
        String name = found.size() == 1 ? service : name(service, copy);
        var bulkhead = bulkheads.bulkhead(name);
        if (attempts == ATTEMPTS || !bulkhead.tryAcquirePermission()) {
          continue;
        }
        try {
          var breaker = breaker(name);
          if (!breaker.tryAcquirePermission()) {
            continue;
          }
          attempts++;
          return call(breaker, uri(copy).apply(request), next);
        } catch (ResourceAccessException e) {
          problem = e;
          if (!isNotConnected(e)) {
            break;
          }
        } finally {
          bulkhead.onComplete();
        }
      }
      throw problem != null
          ? problem
          : new NotCalledException(
              service + " did not answer before, or too many requests already wait");
    };
  }

  /**
   * A slow copy gets less work, because more requests wait for it. Copies that are equally busy
   * keep their order, which changes with every request.
   */
  private List<URI> leastBusyFirst(String service, List<URI> found) {
    return found.size() == 1
        ? found
        : found.stream()
            .sorted(
                comparingInt(copy ->
                    -bulkheads
                        .bulkhead(name(service, copy))
                        .getMetrics()
                        .getAvailableConcurrentCalls()))
            .toList();
  }

  private static String name(String service, URI copy) {
    return service + " " + copy.getAuthority();
  }

  private static ServerResponse call(
      CircuitBreaker breaker, ServerRequest request, HandlerFunction<ServerResponse> next)
      throws Exception {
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
  }

  /**
   * Copies come and go, and a new one gets a new address. Without this, we would always remember
   * the old ones, and the dashboard would show them as broken.
   */
  private void forgetOthers(String system, List<String> names) {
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

  /** Then the copy cannot have done anything, and it is safe to ask another one. */
  private static boolean isNotConnected(ResourceAccessException problem) {
    return problem.getCause() instanceof ConnectException
        || problem.getCause() instanceof HttpConnectTimeoutException;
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
