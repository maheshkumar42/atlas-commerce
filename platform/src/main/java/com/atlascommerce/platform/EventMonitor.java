package com.atlascommerce.platform;

import io.micrometer.core.instrument.Tags;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.stream.Collectors;
import org.apache.kafka.clients.admin.OffsetSpec;
import org.apache.kafka.common.KafkaException;
import org.apache.kafka.common.TopicPartition;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Shows whether events are stuck, before they reach Kafka or after. */
@Component
class EventMonitor implements Measured {

  private static final Logger log = LoggerFactory.getLogger(EventMonitor.class);

  /** Normally an event is sent within a second. */
  private static final Duration LONGEST_WAIT = Duration.ofMinutes(1);

  /**
   * @param oldestUnsent when the first event that is not in Kafka yet was published, or null
   */
  record Status(long unsent, Instant oldestUnsent, List<ConsumerStatus> consumers) {}

  /**
   * @param waiting how many events in Kafka it has not handled yet, or null if Kafka does not
   *     answer
   */
  record ConsumerStatus(String name, Long waiting, long deadLetters) {}

  private record Outbox(long unsent, Instant oldestUnsent) {}

  private final JdbcClient jdbc;
  private final KafkaConnection kafka;
  private final List<EventConsumer> consumers;
  private final DeadLetters deadLetters;

  EventMonitor(
      JdbcClient jdbc,
      KafkaConnection kafka,
      List<EventConsumer> consumers,
      DeadLetters deadLetters) {
    this.jdbc = jdbc;
    this.kafka = kafka;
    this.consumers = consumers;
    this.deadLetters = deadLetters;
  }

  Status status() {
    var outbox = findOutbox();
    return new Status(
        outbox.unsent(),
        outbox.oldestUnsent(),
        consumers.stream()
            .map(consumer ->
                new ConsumerStatus(
                    consumer.name(), countWaiting(consumer), deadLetters.count(consumer.name())))
            .toList());
  }

  @Override
  public List<Measurement> measurements() {
    var all = new ArrayList<Measurement>();
    all.add(
        new Measurement(
            "atlas.outbox.delay.seconds",
            "How long the oldest event has been waiting to be sent to Kafka",
            () -> {
              var oldest = findOutbox().oldestUnsent();
              return oldest == null
                  ? 0
                  : Math.max(0, Duration.between(oldest, Instant.now()).toSeconds());
            }));
    for (EventConsumer consumer : consumers) {
      var tags = Tags.of("consumer", consumer.name());
      all.add(
          new Measurement(
              "atlas.consumer.waiting",
              "Events in Kafka that the consumer has not handled yet",
              tags,
              () -> {
                Long waiting = countWaiting(consumer);
                return waiting == null ? Double.NaN : waiting;
              }));
      all.add(
          new Measurement(
              "atlas.dead.letters",
              "Events that the consumer could not handle",
              tags,
              () -> deadLetters.count(consumer.name())));
    }
    return all;
  }

  @Scheduled(initialDelay = 1, fixedDelay = 5, timeUnit = TimeUnit.MINUTES)
  void reportProblems() {
    var outbox = findOutbox();
    if (outbox.unsent() > 0 && outbox.oldestUnsent().isBefore(Instant.now().minus(LONGEST_WAIT))) {
      log.error(
          "{} events wait for Kafka, the oldest since {}", outbox.unsent(), outbox.oldestUnsent());
    }
    for (EventConsumer consumer : consumers) {
      long count = deadLetters.count(consumer.name());
      if (count > 0) {
        log.error("{} dead letters of {} wait for a decision", count, consumer.name());
      }
    }
  }

  private Outbox findOutbox() {
    return jdbc.sql(
            """
            SELECT count(*) AS unsent, min(occurred_at) AS oldest_unsent
            FROM platform.outbox_event
            WHERE sent_at IS NULL
            """)
        .query(Outbox.class)
        .single();
  }

  private Long countWaiting(EventConsumer consumer) {
    try {
      var admin = kafka.get();
      var partitions =
          admin
              .describeTopics(consumer.topics())
              .allTopicNames()
              .get(5, TimeUnit.SECONDS)
              .values()
              .stream()
              .flatMap(topic ->
                  topic.partitions().stream()
                      .map(info -> new TopicPartition(topic.name(), info.partition())))
              .collect(Collectors.toMap(partition -> partition, partition -> OffsetSpec.latest()));
      var ends = admin.listOffsets(partitions).all().get(5, TimeUnit.SECONDS);
      var handled =
          admin
              .listConsumerGroupOffsets(consumer.name())
              .partitionsToOffsetAndMetadata()
              .get(5, TimeUnit.SECONDS);
      return ends.entrySet().stream()
          .mapToLong(end -> {
            var offset = handled.get(end.getKey());
            return end.getValue().offset() - (offset == null ? 0 : offset.offset());
          })
          .sum();
    } catch (ExecutionException | TimeoutException | KafkaException e) {
      log.warn("Kafka does not say how far {} is", consumer.name(), e);
      return null;
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      return null;
    }
  }
}
