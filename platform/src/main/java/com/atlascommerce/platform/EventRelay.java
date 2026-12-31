package com.atlascommerce.platform;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.kafka.KafkaException;
import org.springframework.kafka.core.KafkaAdmin;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Sends saved events to Kafka.
 *
 * <p>If it stops after sending an event but before saving that, the event is sent again. So every
 * event arrives at least once, and consumers must ignore IDs they have already seen.
 */
@Component
class EventRelay {

  private static final Logger log = LoggerFactory.getLogger(EventRelay.class);

  private static final int BATCH_SIZE = 500;

  /** Longer than one round can take, which the time limits in application.yaml ensure. */
  private static final Duration LEASE = Duration.ofSeconds(30);

  private final JdbcClient jdbc;
  private final KafkaTemplate<String, String> kafka;
  private final KafkaAdmin admin;
  private final JobLease lease;

  private volatile boolean topicsExist;

  EventRelay(
      JdbcClient jdbc, KafkaTemplate<String, String> kafka, KafkaAdmin admin, JobLease lease) {
    this.jdbc = jdbc;
    this.kafka = kafka;
    this.admin = admin;
    this.lease = lease;
  }

  @Scheduled(initialDelay = 1000, fixedDelay = 500)
  void sendNew() {
    while ((!topicsExist || hasUnsent()) && acquireLease() && createTopics() && sendBatch()) {
      // Continues until everything is sent, or something fails.
    }
  }

  /** Sent events are kept for a week, to investigate problems. */
  @Scheduled(initialDelay = 5, fixedDelay = 60, timeUnit = TimeUnit.MINUTES)
  void deleteOld() {
    jdbc.sql("DELETE FROM platform.outbox_event WHERE sent_at < now() - interval '7 days'")
        .update();
  }

  private boolean hasUnsent() {
    return jdbc.sql("SELECT EXISTS (SELECT 1 FROM platform.outbox_event WHERE sent_at IS NULL)")
        .query(Boolean.class)
        .single();
  }

  private boolean acquireLease() {
    return lease.acquire("event-relay", LEASE);
  }

  /** Not at startup, because the application must also start while Kafka is down. */
  private boolean createTopics() {
    if (!topicsExist) {
      topicsExist = admin.initialize();
    }
    return topicsExist;
  }

  /**
   * Sends the oldest events in rounds, with at most one event for each key in a round. So an event
   * is never sent before the previous one with the same key has arrived.
   *
   * @return whether every event was sent
   */
  private boolean sendBatch() {
    List<OutboxEvent> waiting = findUnsent();
    var failedKeys = new HashSet<String>();
    while (!waiting.isEmpty()) {
      if (!acquireLease()) {
        return false;
      }
      var round = new LinkedHashMap<String, OutboxEvent>();
      var later = new ArrayList<OutboxEvent>();
      for (OutboxEvent event : waiting) {
        if (round.putIfAbsent(event.key(), event) != null) {
          later.add(event);
        }
      }
      failedKeys.addAll(sendRound(round));
      later.removeIf(event -> failedKeys.contains(event.key()));
      waiting = later;
    }
    return failedKeys.isEmpty();
  }

  /** Returns the keys whose event did not arrive. */
  private Set<String> sendRound(Map<String, OutboxEvent> round) {
    var results = new LinkedHashMap<String, CompletableFuture<?>>();
    try {
      round.forEach((key, event) -> results.put(key, kafka.send(event.toRecord())));
    } catch (KafkaException e) {
      // Kafka is down. Trying the other events too would only take longer.
      log.warn("Kafka does not accept events. They stay in the outbox.", e);
    }
    var sent = new ArrayList<Long>();
    var failedKeys = new HashSet<>(round.keySet());
    results.forEach((key, result) -> {
      try {
        result.join();
        sent.add(round.get(key).position());
        failedKeys.remove(key);
      } catch (CompletionException e) {
        log.warn("Event {} was not sent. It stays in the outbox.", round.get(key).id(), e);
      }
    });
    markSent(sent);
    return failedKeys;
  }

  private List<OutboxEvent> findUnsent() {
    return jdbc.sql(
            """
            SELECT position, id, topic, key, type, payload, correlation_id, trace_parent,
                   occurred_at
            FROM platform.outbox_event
            WHERE sent_at IS NULL
            ORDER BY position
            LIMIT :limit
            """)
        .param("limit", BATCH_SIZE)
        .query(OutboxEvent.class)
        .list();
  }

  private void markSent(List<Long> positions) {
    if (!positions.isEmpty()) {
      jdbc.sql("UPDATE platform.outbox_event SET sent_at = now() WHERE position IN (:positions)")
          .param("positions", positions)
          .update();
    }
  }
}
