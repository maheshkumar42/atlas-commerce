package com.atlascommerce.platform;

import java.util.UUID;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.common.config.TopicConfig;
import org.slf4j.MDC;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.kafka.config.TopicBuilder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

/** Saves events in the database first. The {@link EventRelay} then sends them to Kafka. */
@Component
public class EventOutbox {

  private final JdbcClient jdbc;
  private final JsonMapper json;
  private final TraceParent trace;

  EventOutbox(JdbcClient jdbc, JsonMapper json, TraceParent trace) {
    this.jdbc = jdbc;
    this.json = json;
    this.trace = trace;
  }

  /** Kafka keeps the events forever, so that consumers can read all of them again. */
  public static NewTopic topic(String name) {
    return TopicBuilder.name(name)
        .partitions(3)
        .config(TopicConfig.RETENTION_MS_CONFIG, "-1")
        .build();
  }

  /**
   * Publishes an event.
   *
   * <p>It must be called in the transaction that makes the change. Then both are saved, or neither.
   * Lock the changed entity first, so that its events are saved in the right order.
   */
  @Transactional(propagation = Propagation.MANDATORY)
  public void publish(DomainEvent event) {
    jdbc.sql(
            """
            INSERT INTO platform.outbox_event (id, topic, key, type, payload, correlation_id,
                trace_parent)
            VALUES (:id, :topic, :key, :type, :payload, :correlationId, :traceParent)
            """)
        .param("id", UUID.randomUUID())
        .param("topic", event.topic())
        .param("key", event.key().toString())
        .param("type", event.type())
        .param("payload", json.writeValueAsString(event))
        .param("correlationId", MDC.get(CorrelationIdFilter.MDC_KEY))
        .param("traceParent", trace.current())
        .update();
  }
}
