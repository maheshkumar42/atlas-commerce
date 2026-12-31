package com.atlascommerce.platform;

import static java.util.Comparator.comparingInt;

import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import java.io.IOException;
import java.net.ConnectException;
import java.net.URI;
import java.net.http.HttpConnectTimeoutException;
import java.net.http.HttpTimeoutException;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpRequest;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.client.ClientHttpRequestExecution;
import org.springframework.http.client.ClientHttpRequestInterceptor;
import org.springframework.http.client.ClientHttpResponse;
import org.springframework.http.client.support.HttpRequestWrapper;

/**
 * Shares our calls among all copies of one system, and protects us if one or all of them do not
 * answer. A call goes to the copy for which the fewest calls are waiting, so a slow one gets less
 * work. Each copy has its own circuit breaker, so a broken one soon gets none.
 *
 * <p>A call that we do not make fails like one without an answer, with an {@link IOException}. So
 * callers need to know nothing about this class.
 */
class ProtectedCalls implements ClientHttpRequestInterceptor {

  /** The system itself, or something it cannot work without, is down. A 500 is only one bug. */
  private static final Set<Integer> DOWN = Set.of(502, 503, 504);

  private static final Set<HttpMethod> REPEATABLE = Set.of(HttpMethod.GET, HttpMethod.PUT);
  private static final int ATTEMPTS = 2;

  static class NotCalledException extends IOException {

    NotCalledException(String message) {
      super(message);
    }
  }

  private final String system;
  private final ServiceCopies copies;
  private final Protections protections;

  ProtectedCalls(String system, ServiceCopies copies, Protections protections) {
    this.system = system;
    this.copies = copies;
    this.protections = protections;
  }

  @Override
  public ClientHttpResponse intercept(
      HttpRequest request, byte[] body, ClientHttpRequestExecution execution) throws IOException {
    var found = copies.of(request.getURI());
    boolean onlyOne = found.size() == 1;
    protections.forgetOthers(system, onlyOne ? List.of() : found.stream().map(this::name).toList());
    IOException problem = null;
    int attempts = 0;
    for (URI copy : onlyOne ? List.of(found.getFirst(), found.getFirst()) : leastBusyFirst(found)) {
      if (onlyOne && problem != null) {
        pause();
      }
      String name = onlyOne ? system : name(copy);
      var bulkhead = protections.bulkhead(name);
      if (attempts == ATTEMPTS || !bulkhead.tryAcquirePermission()) {
        continue;
      }
      try {
        var breaker = protections.breaker(name);
        if (!breaker.tryAcquirePermission()) {
          continue;
        }
        attempts++;
        return call(breaker, at(copy, request), body, execution);
      } catch (IOException e) {
        problem = e;
        if (!canRepeat(request.getMethod(), e, onlyOne)) {
          break;
        }
      } finally {
        bulkhead.onComplete();
      }
    }
    throw problem != null
        ? problem
        : new NotCalledException(system + " did not answer before, or too many calls already wait");
  }

  /** Copies that are equally busy keep their order, which changes with every call. */
  private List<URI> leastBusyFirst(List<URI> found) {
    return found.stream()
        .sorted(
            comparingInt(copy ->
                -protections.bulkhead(name(copy)).getMetrics().getAvailableConcurrentCalls()))
        .toList();
  }

  private String name(URI copy) {
    return system + " " + copy.getAuthority();
  }

  private static HttpRequest at(URI copy, HttpRequest request) {
    return new HttpRequestWrapper(request) {

      @Override
      public URI getURI() {
        return copy;
      }
    };
  }

  private static ClientHttpResponse call(
      CircuitBreaker breaker,
      HttpRequest request,
      byte[] body,
      ClientHttpRequestExecution execution)
      throws IOException {
    long start = breaker.getCurrentTimestamp();
    try {
      var response = ReadResponse.of(execution.execute(request, body));
      HttpStatusCode status = response.getStatusCode();
      long time = breaker.getCurrentTimestamp() - start;
      if (DOWN.contains(status.value())) {
        breaker.onError(time, breaker.getTimestampUnit(), new IOException("HTTP " + status));
      } else {
        breaker.onSuccess(time, breaker.getTimestampUnit());
      }
      return response;
    } catch (IOException e) {
      breaker.onError(breaker.getCurrentTimestamp() - start, breaker.getTimestampUnit(), e);
      throw e;
    } catch (RuntimeException e) {
      // For example, we could not sign in. That says nothing about this system.
      breaker.releasePermission();
      throw e;
    }
  }

  /**
   * One more attempt helps when a server has just stopped or restarted. After a timeout, it would
   * only make customers wait longer, and give a slow system even more work.
   */
  private static boolean canRepeat(HttpMethod method, IOException problem, boolean sameCopy) {
    // Without a connection, the system cannot have done anything.
    if (problem instanceof HttpConnectTimeoutException) {
      return !sameCopy;
    }
    if (problem instanceof HttpTimeoutException) {
      return false;
    }
    return problem instanceof ConnectException || REPEATABLE.contains(method);
  }

  /** Not always the same time, so that waiting requests do not all come back together. */
  private static void pause() throws IOException {
    try {
      Thread.sleep(ThreadLocalRandom.current().nextLong(50, 150));
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IOException("Interrupted while waiting", e);
    }
  }
}
