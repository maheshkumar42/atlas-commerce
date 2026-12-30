package com.atlascommerce.platform;

import java.time.Duration;
import java.time.Instant;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.KafkaException;
import org.apache.kafka.common.TopicPartition;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.kafka.core.ConsumerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** Builds a read model again from all events, for example after its code had a bug. */
@Component
class EventReplay {

  private static final Duration LONGEST_SILENCE = Duration.ofSeconds(30);

  record Result(long events, long deadLetters) {}

  private final JdbcClient jdbc;
  private final ConsumerFactory<String, String> kafka;
  private final ObjectProvider<ReadModel> readModels;
  private final EventInbox inbox;
  private final DeadLetters deadLetters;
  private final AuditLog audit;

  EventReplay(
      JdbcClient jdbc,
      ConsumerFactory<String, String> kafka,
      ObjectProvider<ReadModel> readModels,
      EventInbox inbox,
      DeadLetters deadLetters,
      AuditLog audit) {
    this.jdbc = jdbc;
    this.kafka = kafka;
    this.readModels = readModels;
    this.inbox = inbox;
    this.deadLetters = deadLetters;
    this.audit = audit;
  }

  /**
   * Deletes the data of a read model and handles every event in Kafka again.
   *
   * <p>This is one transaction, so users see the old data until everything is ready, and keep it if
   * something fails. It is the exception to our rule against calling others in a transaction,
   * because it locks nothing that customers need. New events wait until it ends.
   */
  @Transactional
  Result rebuild(String name) {
    ReadModel readModel =
        readModels.stream()
            .filter(model -> model.name().equals(name))
            .findFirst()
            .orElseThrow(() -> new NotFoundException("Read model " + name + " does not exist."));
    inbox.stopOthers(readModel);
    jdbc.sql("DELETE FROM platform.processed_event WHERE consumer = ?").param(name).update();
    jdbc.sql("DELETE FROM platform.dead_letter WHERE consumer = ?").param(name).update();
    readModel.clear();
    long events = handleAll(readModel);
    audit.record("READ_MODEL_REBUILT", name, events + " events");
    return new Result(events, deadLetters.count(name));
  }

  private long handleAll(ReadModel readModel) {
    try (var consumer = kafka.createConsumer()) {
      var partitions =
          readModel.topics().stream()
              .flatMap(topic -> consumer.partitionsFor(topic).stream())
              .map(info -> new TopicPartition(info.topic(), info.partition()))
              .toList();
      consumer.assign(partitions);
      consumer.seekToBeginning(partitions);
      // Later events are not lost. They wait for the normal consumer.
      var ends = consumer.endOffsets(partitions);
      long events = 0;
      var lastProgress = Instant.now();
      while (partitions.stream().anyMatch(p -> consumer.position(p) < ends.get(p))) {
        for (var message : consumer.poll(Duration.ofSeconds(1))) {
          handle(readModel, message);
          events++;
          lastProgress = Instant.now();
        }
        if (lastProgress.plus(LONGEST_SILENCE).isBefore(Instant.now())) {
          throw new KafkaException("Kafka sends no more events");
        }
      }
      return events;
    } catch (KafkaException e) {
      throw new UnavailableException("Kafka does not answer. Nothing was changed.", e);
    }
  }

  /** One broken event must not stop the replay. The savepoint undoes only its changes. */
  private void handle(ReadModel readModel, ConsumerRecord<String, String> message) {
    jdbc.sql("SAVEPOINT before_event").update();
    try {
      inbox.handleOnce(readModel, ReceivedEvent.from(message));
    } catch (RuntimeException e) {
      if (EventErrorHandling.isOutage(e)) {
        throw e;
      }
      jdbc.sql("ROLLBACK TO SAVEPOINT before_event").update();
      deadLetters.save(readModel.name(), message, e);
    }
    jdbc.sql("RELEASE SAVEPOINT before_event").update();
  }
}
