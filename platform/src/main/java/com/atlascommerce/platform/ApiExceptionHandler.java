package com.atlascommerce.platform;

import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.AuthenticationServiceException;
import org.springframework.security.authentication.AuthenticationTrustResolverImpl;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

/** Returns every API error in the RFC 9457 "problem details" format. */
@RestControllerAdvice
class ApiExceptionHandler extends ResponseEntityExceptionHandler {

  private static final Logger log = LoggerFactory.getLogger(ApiExceptionHandler.class);

  record FieldViolation(String field, String message) {}

  @Override
  protected ResponseEntity<Object> handleMethodArgumentNotValid(
      MethodArgumentNotValidException exception,
      HttpHeaders headers,
      HttpStatusCode status,
      WebRequest request) {
    List<FieldViolation> errors =
        exception.getBindingResult().getFieldErrors().stream()
            .map(e -> new FieldViolation(e.getField(), describe(e)))
            .toList();
    ProblemDetail problem = exception.getBody();
    problem.setProperty("errors", errors);
    return handleExceptionInternal(exception, problem, headers, status, request);
  }

  /** Conversion errors contain Java class names, so they get a general message instead. */
  private static String describe(FieldError error) {
    return error.isBindingFailure() ? "has an invalid value" : error.getDefaultMessage();
  }

  @ExceptionHandler(NotFoundException.class)
  ResponseEntity<Object> handleNotFound(NotFoundException exception, WebRequest request) {
    return problem(exception, HttpStatus.NOT_FOUND, exception.getMessage(), request);
  }

  @ExceptionHandler(ConflictException.class)
  ResponseEntity<Object> handleConflict(ConflictException exception, WebRequest request) {
    var status = HttpStatus.CONFLICT;
    var body = ProblemDetail.forStatusAndDetail(status, exception.getMessage());
    exception.details().forEach(body::setProperty);
    return handleExceptionInternal(exception, body, new HttpHeaders(), status, request);
  }

  @ExceptionHandler(UnavailableException.class)
  ResponseEntity<Object> handleUnavailable(UnavailableException exception, WebRequest request) {
    log.warn("Another system does not answer", exception);
    return problem(exception, HttpStatus.SERVICE_UNAVAILABLE, exception.getMessage(), request);
  }

  /** Not 500, because this is no bug, and trying again later helps. */
  @ExceptionHandler({
    CannotCreateTransactionException.class,
    DataAccessResourceFailureException.class,
    QueryTimeoutException.class
  })
  ResponseEntity<Object> handleNoDatabase(RuntimeException exception, WebRequest request) {
    log.warn("The database does not answer", exception);
    return problem(
        exception,
        HttpStatus.SERVICE_UNAVAILABLE,
        "We cannot do this right now. Try again soon.",
        request);
  }

  @ExceptionHandler(OptimisticLockingFailureException.class)
  ResponseEntity<Object> handleConcurrentUpdate(
      OptimisticLockingFailureException exception, WebRequest request) {
    return problem(
        exception,
        HttpStatus.CONFLICT,
        "Someone else changed this data. Reload it and try again.",
        request);
  }

  @ExceptionHandler(BadCredentialsException.class)
  ResponseEntity<Object> handleFailedLogin(BadCredentialsException exception, WebRequest request) {
    return problem(exception, HttpStatus.UNAUTHORIZED, exception.getMessage(), request);
  }

  /** Not 401, because then clients would sign out people whose token is fine. */
  @ExceptionHandler(AuthenticationServiceException.class)
  ResponseEntity<Object> handleNoKey(AuthenticationServiceException exception, WebRequest request) {
    log.warn("Cannot check access tokens", exception);
    return problem(
        exception,
        HttpStatus.SERVICE_UNAVAILABLE,
        "We cannot check your access token right now. Try again soon.",
        request);
  }

  @ExceptionHandler(AuthenticationException.class)
  ResponseEntity<Object> handleNotSignedIn(AuthenticationException exception, WebRequest request) {
    return problem(
        exception, HttpStatus.UNAUTHORIZED, "A valid access token is required.", request);
  }

  @ExceptionHandler(AccessDeniedException.class)
  ResponseEntity<Object> handleForbidden(AccessDeniedException exception, WebRequest request) {
    var user = SecurityContextHolder.getContext().getAuthentication();
    if (!new AuthenticationTrustResolverImpl().isAuthenticated(user)) {
      return problem(
          exception, HttpStatus.UNAUTHORIZED, "A valid access token is required.", request);
    }
    return problem(
        exception, HttpStatus.FORBIDDEN, "You do not have permission to do this.", request);
  }

  @ExceptionHandler(TooManyRequestsException.class)
  ResponseEntity<Object> handleTooManyRequests(
      TooManyRequestsException exception, WebRequest request) {
    var status = HttpStatus.TOO_MANY_REQUESTS;
    var body = ProblemDetail.forStatusAndDetail(status, exception.getMessage());
    var headers = new HttpHeaders();
    headers.set(HttpHeaders.RETRY_AFTER, String.valueOf(exception.retryAfter().toSeconds()));
    return handleExceptionInternal(exception, body, headers, status, request);
  }

  @ExceptionHandler(Exception.class)
  ResponseEntity<Object> handleUnexpected(Exception exception, WebRequest request) {
    log.error("Unexpected error", exception);
    // Never expose internal details to the client.
    return problem(
        exception, HttpStatus.INTERNAL_SERVER_ERROR, "An unexpected error occurred.", request);
  }

  private ResponseEntity<Object> problem(
      Exception exception, HttpStatus status, String detail, WebRequest request) {
    ProblemDetail body = ProblemDetail.forStatusAndDetail(status, detail);
    var headers = new HttpHeaders();
    if (status == HttpStatus.UNAUTHORIZED) {
      headers.set(HttpHeaders.WWW_AUTHENTICATE, "Bearer");
    }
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
