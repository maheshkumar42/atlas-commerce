package com.atlascommerce.platform;

import io.micrometer.observation.ObservationRegistry;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.slf4j.MDC;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/** Passes every event to its consumer once, although Kafka can deliver it several times. */
@Component
public class EventInbox {

  private final JdbcClient jdbc;
  private final TransactionTemplate transaction;
  private final ObservationRegistry observations;

  EventInbox(JdbcClient jdbc, TransactionTemplate transaction, ObservationRegistry observations) {
    this.jdbc = jdbc;
    this.transaction = transaction;
    this.observations = observations;
  }

  /** Handles a message from Kafka. If it fails, {@link EventErrorHandling} decides what to do. */
  public void receive(EventConsumer consumer, ConsumerRecord<String, String> message) {
    String correlationId = ReceivedEvent.header(message, ReceivedEvent.CORRELATION_ID_HEADER);
    try (var ignored = MDC.putCloseable(CorrelationIdFilter.MDC_KEY, correlationId)) {
      describeInTrace(message, correlationId);
      var event = ReceivedEvent.from(message);
      transaction.executeWithoutResult(status -> {
        waitForReplay(consumer);
        handleOnce(consumer, event);
      });
    }
  }

  /** The key of our events is the order, so this finds everything that happened to it. */
  private void describeInTrace(ConsumerRecord<String, String> message, String correlationId) {
    var step = observations.getCurrentObservation();
    if (step != null) {
      step.highCardinalityKeyValue("event.key", String.valueOf(message.key()));
      step.highCardinalityKeyValue(
          "event.type", String.valueOf(ReceivedEvent.header(message, "ce_type")));
      step.highCardinalityKeyValue(CorrelationIdInTraces.ATTRIBUTE, String.valueOf(correlationId));
    }
  }

  /** Must be called in a transaction, so that the ID and the changes are saved together. */
  void handleOnce(EventConsumer consumer, ReceivedEvent event) {
    // If another server handles the same event right now, this waits for its result.
    boolean isNew =
        jdbc.sql(
                    """
                    INSERT INTO platform.processed_event (consumer, event_id)
                    VALUES (:consumer, :eventId)
                    ON CONFLICT DO NOTHING
                    """)
                .param("consumer", consumer.name())
                .param("eventId", event.id())
                .update()
            == 1;
    if (isNew) {
      consumer.handle(event);
    }
  }

  /** Many events can be handled at the same time, but none during a replay. */
  void waitForReplay(EventConsumer consumer) {
    lock("SELECT pg_advisory_xact_lock_shared(hashtextextended(:name, 0))", consumer);
  }

  /** Stops the consumer on all servers until the transaction ends. */
  void stopOthers(EventConsumer consumer) {
    lock("SELECT pg_advisory_xact_lock(hashtextextended(:name, 0))", consumer);
  }

  private void lock(String sql, EventConsumer consumer) {
    jdbc.sql(sql).param("name", "event-consumer:" + consumer.name()).query().listOfRows();
  }
}
