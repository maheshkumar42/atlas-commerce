package com.atlascommerce.gateway;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.Collections;
import java.util.Enumeration;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.regex.Pattern;
import org.slf4j.MDC;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Gives every request an ID, which also appears in the logs of the services that it goes to.
 *
 * <p>It also ignores traces that clients send. Otherwise, they could mix their requests into the
 * traces of others, or make us record everything.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
class CorrelationIdFilter extends OncePerRequestFilter {

  static final String HEADER = "X-Correlation-Id";
  static final String MDC_KEY = "correlationId";

  private static final Set<String> TRACE_HEADERS = Set.of("traceparent", "tracestate", "baggage");

  private static final Pattern VALID_ID = Pattern.compile("[A-Za-z0-9-]{8,64}");

  @Override
  protected void doFilterInternal(
      HttpServletRequest request, HttpServletResponse response, FilterChain chain)
      throws ServletException, IOException {
    String correlationId = resolve(request.getHeader(HEADER));
    response.setHeader(HEADER, correlationId);
    try (var ignored = MDC.putCloseable(MDC_KEY, correlationId)) {
      chain.doFilter(new RequestWithId(request, correlationId), response);
    }
  }

  /** What the services see. */
  private static class RequestWithId extends HttpServletRequestWrapper {

    private final String correlationId;

    RequestWithId(HttpServletRequest request, String correlationId) {
      super(request);
      this.correlationId = correlationId;
    }

    @Override
    public String getHeader(String name) {
      if (isTrace(name)) {
        return null;
      }
      return HEADER.equalsIgnoreCase(name) ? correlationId : super.getHeader(name);
    }

    @Override
    public Enumeration<String> getHeaders(String name) {
      if (isTrace(name)) {
        return Collections.emptyEnumeration();
      }
      return HEADER.equalsIgnoreCase(name)
          ? Collections.enumeration(List.of(correlationId))
          : super.getHeaders(name);
    }

    @Override
    public Enumeration<String> getHeaderNames() {
      var names = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
      names.addAll(Collections.list(super.getHeaderNames()));
      names.removeIf(RequestWithId::isTrace);
      names.add(HEADER);
      return Collections.enumeration(names);
    }

    private static boolean isTrace(String name) {
      return TRACE_HEADERS.contains(name.toLowerCase(Locale.ROOT));
    }
  }

  private static String resolve(String candidate) {
    // Accept only safe values, so a client cannot inject text into our logs.
    return candidate != null && VALID_ID.matcher(candidate).matches()
        ? candidate
        : UUID.randomUUID().toString();
  }
}
