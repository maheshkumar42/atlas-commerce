package com.atlascommerce.platform;

import io.micrometer.core.instrument.MeterRegistry;
import java.util.UUID;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.common.config.TopicConfig;
import org.slf4j.MDC;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.kafka.config.TopicBuilder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.databind.json.JsonMapper;

/** Saves events in the database first. The {@link EventRelay} then sends them to Kafka. */
@Component
public class EventOutbox {

  private final JdbcClient jdbc;
  private final JsonMapper json;
  private final TraceParent trace;
  private final MeterRegistry metrics;

  EventOutbox(JdbcClient jdbc, JsonMapper json, TraceParent trace, MeterRegistry metrics) {
    this.jdbc = jdbc;
    this.json = json;
    this.trace = trace;
    this.metrics = metrics;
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
    countAfterCommit(event.type());
  }

  /**
   * Events are what happens in the business, so counting them here measures orders, payments and
   * shipments in one place. After a crash, a few can be missing. The reports are exact.
   */
  private void countAfterCommit(String type) {
    TransactionSynchronizationManager.registerSynchronization(
        new TransactionSynchronization() {
          @Override
          public void afterCommit() {
            metrics.counter("atlas.events", "type", type).increment();
          }
        });
  }
}
