package com.atlascommerce.platform;

import static java.nio.charset.StandardCharsets.UTF_8;

import java.time.Instant;
import java.util.UUID;
import org.apache.kafka.clients.producer.ProducerRecord;

/** A saved event that waits to be sent. */
record OutboxEvent(
    long position,
    UUID id,
    String topic,
    String key,
    String type,
    String payload,
    String correlationId,
    String traceParent,
    Instant occurredAt) {

  /** The headers follow the CloudEvents standard, so other tools understand them. */
  ProducerRecord<String, String> toRecord() {
    var kafkaRecord = new ProducerRecord<>(topic, key, payload);
    addHeader(kafkaRecord, "ce_specversion", "1.0");
    addHeader(kafkaRecord, "ce_id", id.toString());
    addHeader(kafkaRecord, "ce_source", "/atlas-commerce");
    addHeader(kafkaRecord, "ce_type", type);
    addHeader(kafkaRecord, "ce_time", occurredAt.toString());
    addHeader(kafkaRecord, "content-type", "application/json");
    if (correlationId != null) {
      addHeader(kafkaRecord, "ce_correlationid", correlationId);
    }
    if (traceParent != null) {
      addHeader(kafkaRecord, TraceParent.HEADER, traceParent);
    }
    return kafkaRecord;
  }

  private static void addHeader(
      ProducerRecord<String, String> kafkaRecord, String name, String value) {
    kafkaRecord.headers().add(name, value.getBytes(UTF_8));
  }
}
