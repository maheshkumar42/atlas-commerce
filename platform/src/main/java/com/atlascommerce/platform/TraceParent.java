package com.atlascommerce.platform;

import io.micrometer.tracing.Tracer;
import io.micrometer.tracing.propagation.Propagator;
import java.util.HashMap;
import java.util.Map;
import org.springframework.stereotype.Component;

/**
 * Describes the current step of a trace in one line of text, as the W3C standard says.
 *
 * <p>An event is sent to Kafka later, and by a job. With this text, its consumers still appear in
 * the trace of the request that caused it.
 */
@Component
class TraceParent {

  static final String HEADER = "traceparent";

  private final Tracer tracer;
  private final Propagator propagator;

  TraceParent(Tracer tracer, Propagator propagator) {
    this.tracer = tracer;
    this.propagator = propagator;
  }

  /** Returns null outside a trace. */
  String current() {
    var context = tracer.currentTraceContext().context();
    if (context == null) {
      return null;
    }
    var headers = new HashMap<String, String>();
    propagator.inject(context, headers, Map::put);
    return headers.get(HEADER);
  }
}
