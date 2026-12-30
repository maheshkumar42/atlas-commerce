package com.atlascommerce.platform;

import static java.nio.charset.StandardCharsets.UTF_8;

import java.time.Instant;
import java.util.UUID;
import org.apache.kafka.clients.consumer.ConsumerRecord;

/** An event from Kafka. See {@link OutboxEvent} for the headers. */
public record ReceivedEvent(UUID id, String type, Instant time, String payload) {

  static final String CORRELATION_ID_HEADER = "ce_correlationid";

  static ReceivedEvent from(ConsumerRecord<String, String> message) {
    return from(
        header(message, "ce_id"),
        header(message, "ce_type"),
        header(message, "ce_time"),
        message.value());
  }

  static ReceivedEvent from(String id, String type, String time, String payload) {
    if (id == null || type == null || time == null || payload == null) {
      throw new IllegalArgumentException("The event has no ID, type, time or content");
    }
    return new ReceivedEvent(UUID.fromString(id), type, Instant.parse(time), payload);
  }

  /** Returns null if the message does not have the header. */
  static String header(ConsumerRecord<String, String> message, String name) {
    var header = message.headers().lastHeader(name);
    return header == null || header.value() == null ? null : new String(header.value(), UTF_8);
  }
}
