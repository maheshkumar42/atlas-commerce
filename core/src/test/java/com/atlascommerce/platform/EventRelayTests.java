package com.atlascommerce.platform;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;

import com.atlascommerce.TestcontainersConfiguration;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.kafka.autoconfigure.KafkaConnectionDetails;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.kafka.KafkaException;
import org.springframework.kafka.core.KafkaAdmin;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.ScheduledAnnotationBeanPostProcessor;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.support.TransactionTemplate;

@SpringBootTest
@Import(TestcontainersConfiguration.class)
class EventRelayTests {

  private record Happened(UUID key, int number) implements DomainEvent {

    @Override
    public String topic() {
      return "atlas.orders";
    }

    @Override
    public String type() {
      return "test.happened.v1";
    }
  }

  @Autowired private EventOutbox outbox;
  @Autowired private EventRelay relay;
  @Autowired private JobLease lease;
  @Autowired private ApplicationContext context;
  @Autowired private KafkaAdmin admin;
  @Autowired private KafkaConnectionDetails kafka;
  @Autowired private JdbcClient jdbc;
  @Autowired private TransactionTemplate transaction;

  private final UUID key = UUID.randomUUID();
  private final UUID otherKey = UUID.randomUUID();

  @BeforeEach
  void sendEventsOfOtherTests() {
    relay.sendNew();
  }

  @Test
  void jobsNeverRunDuringTests() {
    assertThat(context.getBeansOfType(ScheduledAnnotationBeanPostProcessor.class)).isEmpty();
  }

  @Test
  void sendsEventsInOrder() {
    try (var ignored = MDC.putCloseable(CorrelationIdFilter.MDC_KEY, "request-1")) {
      publish(key, 1, 2, 3);
    }

    relay.sendNew();
    relay.sendNew();

    var records = received(key);
    assertThat(records)
        .extracting(ConsumerRecord::value)
        .containsExactly(json(key, 1), json(key, 2), json(key, 3));
    assertThat(header(records.getFirst(), "ce_type")).isEqualTo("test.happened.v1");
    assertThat(header(records.getFirst(), "ce_specversion")).isEqualTo("1.0");
    assertThat(header(records.getFirst(), "ce_correlationid")).isEqualTo("request-1");
    assertThat(header(records.getFirst(), "ce_time")).endsWith("Z");
    assertThat(records).extracting(found -> header(found, "ce_id")).doesNotHaveDuplicates();
  }

  @Test
  void anEventIsSavedOnlyWithItsChange() {
    transaction.executeWithoutResult(status -> {
      outbox.publish(new Happened(key, 1));
      status.setRollbackOnly();
    });

    assertThat(unsent(key)).isZero();
    assertThatExceptionOfType(IllegalTransactionStateException.class)
        .isThrownBy(() -> outbox.publish(new Happened(key, 1)));
  }

  @Test
  void eventsWaitWhileKafkaIsDown() {
    publish(key, 1, 2);

    relayWith(
            message -> {
              throw new KafkaException("Down");
            })
        .sendNew();
    assertThat(unsent(key)).isEqualTo(2);

    relay.sendNew();
    assertThat(received(key)).hasSize(2);
  }

  @Test
  void aFailedEventHoldsBackOnlyTheNextOnesWithItsKey() {
    publish(key, 1, 2);
    publish(otherKey, 1, 2);
    var tried = new ArrayList<String>();

    relayWith(
            message -> {
              tried.add(message.value());
              return message.key().equals(key.toString())
                  ? CompletableFuture.failedFuture(new KafkaException("Too large"))
                  : CompletableFuture.completedFuture(null);
            })
        .sendNew();

    assertThat(tried).containsExactly(json(key, 1), json(otherKey, 1), json(otherKey, 2));
    assertThat(unsent(key)).isEqualTo(2);
    assertThat(unsent(otherKey)).isZero();
  }

  @Test
  void onlyOneServerSends() {
    publish(key, 1);
    jdbc.sql("UPDATE platform.job_lease SET holder = ? WHERE job = 'event-relay'")
        .param(UUID.randomUUID())
        .update();

    relay.sendNew();
    assertThat(unsent(key)).isEqualTo(1);

    jdbc.sql("UPDATE platform.job_lease SET expires_at = now() - interval '1 second'").update();
    relay.sendNew();
    assertThat(unsent(key)).isZero();
  }

  @Test
  void aLeaseBelongsToOneServerUntilItEnds() {
    String job = "test-" + UUID.randomUUID();
    UUID first = UUID.randomUUID();
    UUID second = UUID.randomUUID();

    assertThat(lease.acquire(job, Duration.ofMinutes(1), first)).isTrue();
    assertThat(lease.acquire(job, Duration.ofMinutes(1), second)).isFalse();
    assertThat(lease.acquire(job, Duration.ofSeconds(-1), first)).as("extends it").isTrue();
    assertThat(lease.acquire(job, Duration.ofMinutes(1), second)).isTrue();
  }

  @Test
  void deletesOnlyOldEventsThatWereSent() {
    publish(key, 1);
    relay.sendNew();
    publish(key, 2);
    publish(otherKey, 1);
    jdbc.sql("UPDATE platform.outbox_event SET occurred_at = now() - interval '8 days'").update();
    jdbc.sql(
            "UPDATE platform.outbox_event SET sent_at = now() - interval '8 days' WHERE key = ? AND sent_at IS NOT NULL")
        .param(key.toString())
        .update();

    relay.deleteOld();

    assertThat(saved(key)).isEqualTo(1);
    assertThat(unsent(key)).isEqualTo(1);
    assertThat(unsent(otherKey)).isEqualTo(1);
  }

  private interface Sender {
    CompletableFuture<?> send(ProducerRecord<String, String> message);
  }

  /** A relay whose connection to Kafka behaves as the test wants. */
  @SuppressWarnings("unchecked")
  private EventRelay relayWith(Sender sender) {
    KafkaTemplate<String, String> template = mock(KafkaTemplate.class);
    doAnswer(call -> sender.send(call.getArgument(0)))
        .when(template)
        .send(any(ProducerRecord.class));
    return new EventRelay(jdbc, template, admin, lease);
  }

  private void publish(UUID key, int... numbers) {
    for (int number : numbers) {
      transaction.executeWithoutResult(status -> outbox.publish(new Happened(key, number)));
    }
  }

  private static String json(UUID key, int number) {
    return "{\"key\":\"%s\",\"number\":%d}".formatted(key, number);
  }

  private long saved(UUID key) {
    return count("key = ?", key);
  }

  private long unsent(UUID key) {
    return count("key = ? AND sent_at IS NULL", key);
  }

  private long count(String condition, UUID key) {
    return jdbc.sql("SELECT count(*) FROM platform.outbox_event WHERE " + condition)
        .param(key.toString())
        .query(Long.class)
        .single();
  }

  /** Reads the whole topic, and returns the events with this key. */
  private List<ConsumerRecord<String, String>> received(UUID key) {
    Map<String, Object> settings =
        Map.of("bootstrap.servers", String.join(",", kafka.getBootstrapServers()));
    var found = new ArrayList<ConsumerRecord<String, String>>();
    try (var consumer =
        new KafkaConsumer<>(settings, new StringDeserializer(), new StringDeserializer())) {
      var partitions =
          consumer.partitionsFor("atlas.orders").stream()
              .map(info -> new TopicPartition(info.topic(), info.partition()))
              .toList();
      consumer.assign(partitions);
      consumer.seekToBeginning(partitions);
      var ends = consumer.endOffsets(partitions);
      while (partitions.stream().anyMatch(p -> consumer.position(p) < ends.get(p))) {
        consumer.poll(Duration.ofSeconds(1)).forEach(found::add);
      }
    }
    found.removeIf(message -> !message.key().equals(key.toString()));
    return found;
  }

  private static String header(ConsumerRecord<String, String> message, String name) {
    return new String(message.headers().lastHeader(name).value(), UTF_8);
  }
}
