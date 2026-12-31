package com.atlascommerce.platform;

import io.github.resilience4j.bulkhead.Bulkhead;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import java.io.IOException;
import java.net.ConnectException;
import java.net.http.HttpTimeoutException;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpRequest;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.client.ClientHttpRequestExecution;
import org.springframework.http.client.ClientHttpRequestInterceptor;
import org.springframework.http.client.ClientHttpResponse;

/**
 * Protects us from one system that does not answer.
 *
 * <p>A call that we do not make fails like one without an answer, with an {@link IOException}. So
 * callers need to know nothing about this class.
 */
class ProtectedCalls implements ClientHttpRequestInterceptor {

  /** The system itself, or something it cannot work without, is down. A 500 is only one bug. */
  private static final Set<Integer> DOWN = Set.of(502, 503, 504);

  private static final Set<HttpMethod> REPEATABLE = Set.of(HttpMethod.GET, HttpMethod.PUT);

  static class NotCalledException extends IOException {

    NotCalledException(String message) {
      super(message);
    }
  }

  private final CircuitBreaker breaker;
  private final Bulkhead bulkhead;

  ProtectedCalls(CircuitBreaker breaker, Bulkhead bulkhead) {
    this.breaker = breaker;
    this.bulkhead = bulkhead;
  }

  @Override
  public ClientHttpResponse intercept(
      HttpRequest request, byte[] body, ClientHttpRequestExecution execution) throws IOException {
    try {
      return callOnce(request, body, execution);
    } catch (IOException e) {
      if (!canRepeat(request.getMethod(), e)) {
        throw e;
      }
      pause();
      return callOnce(request, body, execution);
    }
  }

  private ClientHttpResponse callOnce(
      HttpRequest request, byte[] body, ClientHttpRequestExecution execution) throws IOException {
    if (!bulkhead.tryAcquirePermission()) {
      throw new NotCalledException("Too many requests already wait for " + breaker.getName());
    }
    try {
      return callIfClosed(request, body, execution);
    } finally {
      bulkhead.onComplete();
    }
  }

  private ClientHttpResponse callIfClosed(
      HttpRequest request, byte[] body, ClientHttpRequestExecution execution) throws IOException {
    if (!breaker.tryAcquirePermission()) {
      throw new NotCalledException(breaker.getName() + " did not answer the last requests");
    }
    long start = breaker.getCurrentTimestamp();
    try {
      var response = execution.execute(request, body);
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
   * One more attempt helps when a server has just restarted. After a timeout, it would only make
   * customers wait longer, and give a slow system even more work.
   */
  private static boolean canRepeat(HttpMethod method, IOException problem) {
    if (problem instanceof NotCalledException || problem instanceof HttpTimeoutException) {
      return false;
    }
    // Without a connection, the system cannot have done anything.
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
