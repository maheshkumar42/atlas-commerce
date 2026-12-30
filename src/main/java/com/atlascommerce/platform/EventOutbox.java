package com.atlascommerce.platform;

import java.util.UUID;
import org.slf4j.MDC;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

/** Saves events in the database first. The {@link EventRelay} then sends them to Kafka. */
@Component
public class EventOutbox {

  private final JdbcClient jdbc;
  private final JsonMapper json;

  EventOutbox(JdbcClient jdbc, JsonMapper json) {
    this.jdbc = jdbc;
    this.json = json;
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
            INSERT INTO platform.outbox_event (id, topic, key, type, payload, correlation_id)
            VALUES (:id, :topic, :key, :type, :payload, :correlationId)
            """)
        .param("id", UUID.randomUUID())
        .param("topic", event.topic())
        .param("key", event.key().toString())
        .param("type", event.type())
        .param("payload", json.writeValueAsString(event))
        .param("correlationId", MDC.get(CorrelationIdFilter.MDC_KEY))
        .update();
  }
}
