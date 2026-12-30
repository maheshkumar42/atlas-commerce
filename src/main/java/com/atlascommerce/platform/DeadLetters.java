package com.atlascommerce.platform;

import java.util.List;
import java.util.UUID;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/** Keeps events that a consumer could not handle, until an admin retries or discards them. */
@Component
class DeadLetters {

  private static final Logger log = LoggerFactory.getLogger(DeadLetters.class);

  private static final int LONGEST_ERROR = 1000;

  private final JdbcClient jdbc;
  private final EventInbox inbox;
  private final List<EventConsumer> consumers;
  private final AuditLog audit;
  private final TransactionTemplate transaction;

  DeadLetters(
      JdbcClient jdbc,
      EventInbox inbox,
      List<EventConsumer> consumers,
      AuditLog audit,
      TransactionTemplate transaction) {
    this.jdbc = jdbc;
    this.inbox = inbox;
    this.consumers = consumers;
    this.audit = audit;
    this.transaction = transaction;
  }

  void save(String consumer, ConsumerRecord<?, ?> message, Exception exception) {
    @SuppressWarnings("unchecked")
    var event = (ConsumerRecord<String, String>) message;
    log.error(
        "{} cannot handle the event at {}-{}@{}. It is now a dead letter.",
        consumer,
        event.topic(),
        event.partition(),
        event.offset(),
        exception);
    // The same event can fail twice, if we stop before Kafka knows that we are done with it.
    jdbc.sql(
            """
            INSERT INTO platform.dead_letter (id, consumer, topic, partition, "offset",
                event_id, type, time, correlation_id, payload, error)
            VALUES (:id, :consumer, :topic, :partition, :offset,
                :eventId, :type, :time, :correlationId, :payload, :error)
            ON CONFLICT (consumer, topic, partition, "offset")
                DO UPDATE SET error = excluded.error, failed_at = excluded.failed_at
            """)
        .param("id", UUID.randomUUID())
        .param("consumer", consumer)
        .param("topic", event.topic())
        .param("partition", event.partition())
        .param("offset", event.offset())
        .param("eventId", clean(ReceivedEvent.header(event, "ce_id")))
        .param("type", clean(ReceivedEvent.header(event, "ce_type")))
        .param("time", clean(ReceivedEvent.header(event, "ce_time")))
        .param(
            "correlationId",
            clean(ReceivedEvent.header(event, ReceivedEvent.CORRELATION_ID_HEADER)))
        .param("payload", clean(event.value()))
        .param("error", describe(exception))
        .update();
  }

  /** Returns the 100 oldest, because their problem came first. */
  List<DeadLetter> findOldest() {
    return jdbc.sql("SELECT * FROM platform.dead_letter ORDER BY failed_at, id LIMIT 100")
        .query(DeadLetter.class)
        .list();
  }

  long count(String consumer) {
    return jdbc.sql("SELECT count(*) FROM platform.dead_letter WHERE consumer = ?")
        .param(consumer)
        .query(Long.class)
        .single();
  }

  /** Handles the event again, for example after its bug was fixed. */
  void retry(UUID id) {
    try {
      transaction.executeWithoutResult(status -> {
        var consumer = consumer(find(id).consumer());
        // First this lock and then the row, as in a replay. Otherwise they could block each other.
        inbox.waitForReplay(consumer);
        var letter = delete(id);
        audit.record("DEAD_LETTER_RETRIED", id, describe(letter));
        inbox.handleOnce(
            consumer,
            ReceivedEvent.from(letter.eventId(), letter.type(), letter.time(), letter.payload()));
      });
    } catch (NotFoundException e) {
      throw e;
    } catch (RuntimeException e) {
      log.warn("Dead letter {} failed again", id, e);
      jdbc.sql("UPDATE platform.dead_letter SET error = ?, failed_at = now() WHERE id = ?")
          .param(describe(e))
          .param(id)
          .update();
      throw new ConflictException("The event failed again. The dead letter shows the new error.");
    }
  }

  /** Gives up. The consumer never handles this event, unless it is replayed. */
  @Transactional
  void discard(UUID id) {
    var letter = delete(id);
    audit.record("DEAD_LETTER_DISCARDED", id, describe(letter));
  }

  private DeadLetter find(UUID id) {
    return findOrDelete("SELECT * FROM platform.dead_letter WHERE id = ?", id);
  }

  private DeadLetter delete(UUID id) {
    return findOrDelete("DELETE FROM platform.dead_letter WHERE id = ? RETURNING *", id);
  }

  private DeadLetter findOrDelete(String sql, UUID id) {
    return jdbc.sql(sql)
        .param(id)
        .query(DeadLetter.class)
        .optional()
        .orElseThrow(() -> new NotFoundException("Dead letter " + id + " does not exist."));
  }

  private EventConsumer consumer(String name) {
    return consumers.stream()
        .filter(consumer -> consumer.name().equals(name))
        .findFirst()
        .orElseThrow(() -> new IllegalStateException("Consumer " + name + " does not exist"));
  }

  private static String describe(DeadLetter letter) {
    return letter.consumer() + ": " + letter.eventId();
  }

  private static String describe(Exception exception) {
    Throwable cause = NestedExceptionUtils.getMostSpecificCause(exception);
    String error = clean(cause.getClass().getSimpleName() + ": " + cause.getMessage());
    return error.substring(0, Math.min(error.length(), LONGEST_ERROR));
  }

  /** PostgreSQL cannot save this character. Without this, such an event would block the others. */
  private static String clean(String text) {
    return text == null ? null : text.replace("\0", "");
  }
}
