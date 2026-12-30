package com.atlascommerce.gateway;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.servlet.HandlerExceptionResolver;

/**
 * Rejects paths that a service could read in another way than the gateway.
 *
 * <p>For example, "/api/v1/%2e%2e/%2e%2e/internal" looks like a part of the API here, but could
 * mean "/internal" there.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 1)
class StrictPathFilter extends OncePerRequestFilter {

  private static final Pattern UNCLEAR =
      Pattern.compile("//|\\\\|;|/\\.{1,2}(/|$)|%(2e|2f|5c|3b|25|00)", Pattern.CASE_INSENSITIVE);

  static class UnclearPathException extends RuntimeException {}

  private final HandlerExceptionResolver errors;

  StrictPathFilter(@Qualifier("handlerExceptionResolver") HandlerExceptionResolver errors) {
    this.errors = errors;
  }

  @Override
  protected void doFilterInternal(
      HttpServletRequest request, HttpServletResponse response, FilterChain chain)
      throws ServletException, IOException {
    if (UNCLEAR.matcher(request.getRequestURI()).find()) {
      errors.resolveException(request, response, null, new UnclearPathException());
      return;
    }
    chain.doFilter(request, response);
  }
}
