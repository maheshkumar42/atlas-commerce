package com.atlascommerce.platform;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.UUID;
import java.util.regex.Pattern;
import org.slf4j.MDC;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/** Gives every request an ID that appears in its logs, response header and error body. */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
class CorrelationIdFilter extends OncePerRequestFilter {

  static final String HEADER = "X-Correlation-Id";
  static final String MDC_KEY = "correlationId";

  private static final Pattern VALID_ID = Pattern.compile("[A-Za-z0-9-]{8,64}");

  @Override
  protected void doFilterInternal(
      HttpServletRequest request, HttpServletResponse response, FilterChain chain)
      throws ServletException, IOException {
    String correlationId = resolve(request.getHeader(HEADER));
    response.setHeader(HEADER, correlationId);
    try (var ignored = MDC.putCloseable(MDC_KEY, correlationId)) {
      chain.doFilter(request, response);
    }
  }

  private static String resolve(String candidate) {
    // Accept only safe values, so a client cannot inject text into our logs.
    return candidate != null && VALID_ID.matcher(candidate).matches()
        ? candidate
        : UUID.randomUUID().toString();
  }
}
