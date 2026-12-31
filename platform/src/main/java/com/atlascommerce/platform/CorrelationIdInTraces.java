package com.atlascommerce.platform;

import io.opentelemetry.context.Context;
import io.opentelemetry.sdk.trace.ReadWriteSpan;
import io.opentelemetry.sdk.trace.ReadableSpan;
import io.opentelemetry.sdk.trace.SpanProcessor;
import org.slf4j.MDC;
import org.springframework.stereotype.Component;

/** Lets us find the trace of a request with the ID that the customer sees in an error message. */
@Component
class CorrelationIdInTraces implements SpanProcessor {

  static final String ATTRIBUTE = "correlation.id";

  @Override
  public void onStart(Context parent, ReadWriteSpan span) {
    String correlationId = MDC.get(CorrelationIdFilter.MDC_KEY);
    if (correlationId != null) {
      span.setAttribute(ATTRIBUTE, correlationId);
    }
  }

  @Override
  public boolean isStartRequired() {
    return true;
  }

  @Override
  public void onEnd(ReadableSpan span) {}

  @Override
  public boolean isEndRequired() {
    return false;
  }
}
