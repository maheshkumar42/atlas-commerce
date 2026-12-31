package com.atlascommerce;

import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.context.Context;
import io.opentelemetry.sdk.trace.ReadWriteSpan;
import io.opentelemetry.sdk.trace.ReadableSpan;
import io.opentelemetry.sdk.trace.SpanProcessor;
import io.opentelemetry.sdk.trace.data.SpanData;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/** Remembers the finished steps of all traces. */
public class RecordedSpans implements SpanProcessor {

  private final List<SpanData> spans = new CopyOnWriteArrayList<>();

  /** Returns the steps that have this value. */
  public List<SpanData> with(String attribute, String value) {
    return spans.stream()
        .filter(span -> value.equals(span.getAttributes().get(AttributeKey.stringKey(attribute))))
        .toList();
  }

  @Override
  public void onStart(Context parent, ReadWriteSpan span) {}

  @Override
  public boolean isStartRequired() {
    return false;
  }

  @Override
  public void onEnd(ReadableSpan span) {
    spans.add(span.toSpanData());
  }

  @Override
  public boolean isEndRequired() {
    return true;
  }
}
