package com.atlascommerce.gateway;

import java.net.http.HttpConnectTimeoutException;
import java.net.http.HttpTimeoutException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

/** Returns the errors of the gateway itself in the same form as those of the services. */
@RestControllerAdvice
class GatewayExceptionHandler extends ResponseEntityExceptionHandler {

  private static final Logger log = LoggerFactory.getLogger(GatewayExceptionHandler.class);

  /** A service does not answer. We do not try again, because it may already have done the work. */
  @ExceptionHandler(ResourceAccessException.class)
  ResponseEntity<Object> handleNoAnswer(ResourceAccessException exception, WebRequest request) {
    var cause = NestedExceptionUtils.getMostSpecificCause(exception);
    log.warn("A service does not answer: {}", exception.getMessage());
    if (cause instanceof HttpTimeoutException && !(cause instanceof HttpConnectTimeoutException)) {
      return problem(
          exception,
          HttpStatus.GATEWAY_TIMEOUT,
          "The answer took too long. Your request may still be carried out.",
          null,
          request);
    }
    return problem(
        exception,
        HttpStatus.SERVICE_UNAVAILABLE,
        "This part of Atlas is not available at the moment. Try again soon.",
        "10",
        request);
  }

  @ExceptionHandler(RateLimitFilter.TooManyRequestsException.class)
  ResponseEntity<Object> handleTooManyRequests(
      RateLimitFilter.TooManyRequestsException exception, WebRequest request) {
    return problem(
        exception,
        HttpStatus.TOO_MANY_REQUESTS,
        "Too many requests. Try again later.",
        String.valueOf(exception.retryAfter().toSeconds()),
        request);
  }

  @ExceptionHandler(StrictPathFilter.UnclearPathException.class)
  ResponseEntity<Object> handleUnclearPath(
      StrictPathFilter.UnclearPathException exception, WebRequest request) {
    return problem(exception, HttpStatus.BAD_REQUEST, "The path is not valid.", null, request);
  }

  @ExceptionHandler(Exception.class)
  ResponseEntity<Object> handleUnexpected(Exception exception, WebRequest request) {
    log.error("Unexpected error", exception);
    return problem(
        exception,
        HttpStatus.INTERNAL_SERVER_ERROR,
        "An unexpected error occurred.",
        null,
        request);
  }

  private ResponseEntity<Object> problem(
      Exception exception,
      HttpStatus status,
      String detail,
      String retryAfterSeconds,
      WebRequest request) {
    var headers = new HttpHeaders();
    if (retryAfterSeconds != null) {
      headers.set(HttpHeaders.RETRY_AFTER, retryAfterSeconds);
    }
    var body = ProblemDetail.forStatusAndDetail(status, detail);
    return handleExceptionInternal(exception, body, headers, status, request);
  }

  @Override
  protected ResponseEntity<Object> createResponseEntity(
      Object body, HttpHeaders headers, HttpStatusCode status, WebRequest request) {
    if (body instanceof ProblemDetail problem) {
      problem.setProperty("correlationId", MDC.get(CorrelationIdFilter.MDC_KEY));
    }
    return super.createResponseEntity(body, headers, status, request);
  }
}
