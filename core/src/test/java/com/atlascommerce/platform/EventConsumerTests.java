package com.atlascommerce.platform;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.tuple;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;

import com.atlascommerce.TestcontainersConfiguration;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.stream.Stream;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.admin.RecordsToDelete;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.config.ConfigResource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.config.KafkaListenerEndpointRegistry;
import org.springframework.kafka.core.KafkaAdmin;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.util.backoff.BackOffExecution;

@SpringBootTest
@AutoConfigureMockMvc
@ExtendWith(OutputCaptureExtension.class)
@Import({TestcontainersConfiguration.class, EventConsumerTests.Configuration.class})
class EventConsumerTests {

  private static final String TOPIC = "test.events";
  private static final String NAME = "test-consumer";

  @Autowired private MockMvcTester mvc;
  @Autowired private EventInbox inbox;
  @Autowired private DeadLetters deadLetters;
  @Autowired private EventReplay replay;
  @Autowired private EventMonitor monitor;
  @Autowired private Effects effects;
  @Autowired private KafkaTemplate<String, String> kafka;
  @Autowired private KafkaAdmin admin;
  @Autowired private KafkaListenerEndpointRegistry listeners;
  @Autowired private JdbcClient jdbc;
  @Autowired private TransactionTemplate transaction;

  /** Saves the ID of each event it handles, and fails for some types. */
  static class Effects implements ReadModel {

    private final EventInbox inbox;
    private final JdbcClient jdbc;

    private volatile boolean bug = true;
    private volatile boolean outage;
    private volatile String correlationId;

    Effects(EventInbox inbox, JdbcClient jdbc) {
      this.inbox = inbox;
      this.jdbc = jdbc;
    }

    @KafkaListener(id = NAME, topics = TOPIC)
    void receive(ConsumerRecord<String, String> message) {
      inbox.receive(this, message);
    }

    @Override
    public String name() {
      return NAME;
    }

    @Override
    public List<String> topics() {
      return List.of(TOPIC);
    }

    @Override
    public void handle(ReceivedEvent event) {
      correlationId = MDC.get(CorrelationIdFilter.MDC_KEY);
      jdbc.sql("INSERT INTO effect VALUES (?)").param(event.id()).update();
      if (outage) {
        throw new DataAccessResourceFailureException("Down");
      }
      if (bug && event.type().equals("fails")) {
        jdbc.sql("SELECT 1 / 0").query().singleValue();
      }
    }

    @Override
    public void clear() {
      jdbc.sql("DELETE FROM effect").update();
    }

    List<UUID> saved() {
      return jdbc.sql("SELECT id FROM effect").query(UUID.class).list();
    }
  }

  @TestConfiguration(proxyBeanMethods = false)
  static class Configuration {

    @Bean
    NewTopic testTopic() {
      return EventOutbox.topic(TOPIC);
    }

    @Bean
    Effects effects(EventInbox inbox, JdbcClient jdbc) {
      return new Effects(inbox, jdbc);
    }
  }

  @BeforeEach
  void startWithoutEvents() throws Exception {
    effects.bug = true;
    effects.outage = false;
    jdbc.sql("CREATE TABLE IF NOT EXISTS effect (id UUID PRIMARY KEY)").update();
    jdbc.sql("DELETE FROM effect").update();
    jdbc.sql("DELETE FROM platform.dead_letter").update();
    jdbc.sql("DELETE FROM platform.processed_event").update();
    admin.initialize();
    try (var client = Admin.create(admin.getConfigurationProperties())) {
      var partitions =
          client.describeTopics(List.of(TOPIC)).allTopicNames().get().get(TOPIC).partitions();
      var all = new HashMap<TopicPartition, RecordsToDelete>();
      partitions.forEach(info ->
          all.put(new TopicPartition(TOPIC, info.partition()), RecordsToDelete.beforeOffset(-1)));
      client.deleteRecords(all).all().get();
    }
  }

  @Test
  void anEventThatArrivesTwiceIsHandledOnce() {
    var id = UUID.randomUUID();

    inbox.receive(effects, received(id, "works"));
    inbox.receive(effects, received(id, "works"));

    assertThat(effects.saved()).containsExactly(id);
    assertThat(effects.correlationId).isEqualTo("request-1");
    assertThat(MDC.get(CorrelationIdFilter.MDC_KEY)).isNull();
  }

  @Test
  void aFailedEventLeavesNothingBehindAndCanBeHandledLater() {
    var id = UUID.randomUUID();

    assertThatExceptionOfType(RuntimeException.class)
        .isThrownBy(() -> inbox.receive(effects, received(id, "fails")));
    assertThat(effects.saved()).isEmpty();

    effects.bug = false;
    inbox.receive(effects, received(id, "fails"));
    assertThat(effects.saved()).containsExactly(id);
  }

  @Test
  void brokenEventsDoNotBlockTheOthers() throws Exception {
    var good = UUID.randomUUID();
    var bad = UUID.randomUUID();
    long before = waiting();
    kafka.send(new ProducerRecord<>(TOPIC, 0, "key", "no headers, and a \0")).get();
    send(bad, "fails");
    send(good, "works");
    assertThat(waiting()).isEqualTo(before + 3);

    var listener = listeners.getListenerContainer(NAME);
    listener.start();
    try {
      await(() -> effects.saved().contains(good) && waiting() == 0);
    } finally {
      listener.stop();
    }

    assertThat(effects.saved()).containsExactly(good);
    assertThat(deadLetters.findOldest())
        .extracting(DeadLetter::consumer, DeadLetter::eventId)
        .containsExactly(tuple(NAME, null), tuple(NAME, bad.toString()));
    assertThat(deadLetters.findOldest().getLast().error()).contains("division by zero");
    assertThat(monitor.status().consumers()).contains(new EventMonitor.ConsumerStatus(NAME, 0L, 2));
  }

  @Test
  void onlyOutagesAreRetriedWithoutAnEnd() {
    var bug = new IllegalStateException("Listener", new IllegalArgumentException());
    var outage = new IllegalStateException("Listener", new CannotCreateTransactionException(""));

    assertThat(waits(bug, 4)).containsExactly(1000L, 2000L, 4000L, BackOffExecution.STOP);
    assertThat(waits(outage, 1000)).endsWith(30_000L).doesNotContain(BackOffExecution.STOP);
  }

  private static List<Long> waits(Exception exception, int count) {
    var execution = EventErrorHandling.backOff(exception).start();
    return Stream.generate(execution::nextBackOff).limit(count).toList();
  }

  @Test
  void deadLettersCanBeRetried() {
    var id = UUID.randomUUID();
    deadLetters.save(NAME, received(id, "fails"), new IllegalStateException("First"));
    deadLetters.save(NAME, received(id, "fails"), new IllegalStateException("Second"));
    var letter = deadLetters.findOldest().getFirst();
    assertThat(deadLetters.findOldest()).hasSize(1);
    assertThat(letter.error()).isEqualTo("IllegalStateException: Second");

    try (var ignored = MDC.putCloseable(CorrelationIdFilter.MDC_KEY, "request-2")) {
      assertThatExceptionOfType(ConflictException.class)
          .isThrownBy(() -> deadLetters.retry(letter.id()));
      assertThat(MDC.get(CorrelationIdFilter.MDC_KEY)).isEqualTo("request-2");
    }
    assertThat(deadLetters.findOldest().getFirst().error()).contains("division by zero");
    assertThat(effects.saved()).isEmpty();

    effects.bug = false;
    deadLetters.retry(letter.id());
    assertThat(deadLetters.findOldest()).isEmpty();
    assertThat(effects.saved()).containsExactly(id);
    assertThatExceptionOfType(NotFoundException.class)
        .isThrownBy(() -> deadLetters.retry(letter.id()));
  }

  @Test
  void deadLettersCanBeDiscarded() {
    deadLetters.save(NAME, received(UUID.randomUUID(), "fails"), new IllegalStateException());
    var id = deadLetters.findOldest().getFirst().id();

    deadLetters.discard(id);

    assertThat(deadLetters.findOldest()).isEmpty();
    assertThat(
            jdbc.sql("SELECT action FROM platform.audit_entry WHERE subject = ?")
                .param(id.toString())
                .query(String.class)
                .single())
        .isEqualTo("DEAD_LETTER_DISCARDED");
  }

  @Test
  void managersRepairProblemsWithTheApi() {
    var retried = UUID.randomUUID();
    effects.bug = false;
    deadLetters.save(NAME, received(retried, "fails"), new IllegalStateException());
    assertThat(call(HttpMethod.POST, "/dead-letters/" + onlyDeadLetter() + "/retry"))
        .hasStatus(HttpStatus.NO_CONTENT);
    assertThat(effects.saved()).containsExactly(retried);

    deadLetters.save(NAME, received(UUID.randomUUID(), "fails"), new IllegalStateException());
    assertThat(call(HttpMethod.DELETE, "/dead-letters/" + onlyDeadLetter()))
        .hasStatus(HttpStatus.NO_CONTENT);
    assertThat(effects.saved()).containsExactly(retried);
    assertThat(deadLetters.findOldest()).isEmpty();
    assertThat(call(HttpMethod.POST, "/read-models/" + NAME + "/rebuild"))
        .hasStatusOk()
        .bodyJson()
        .extractingPath("$.deadLetters")
        .isEqualTo(0);
  }

  @Test
  void reportsEventsThatNeedHelp(CapturedOutput output) {
    deadLetters.save(NAME, received(UUID.randomUUID(), "fails"), new IllegalStateException());

    monitor.reportProblems();

    assertThat(output).contains("1 dead letters of " + NAME + " wait for a decision");
  }

  private UUID onlyDeadLetter() {
    assertThat(deadLetters.findOldest()).hasSize(1);
    return deadLetters.findOldest().getFirst().id();
  }

  private MvcTestResult call(HttpMethod method, String path) {
    return mvc.method(method)
        .uri("/api/v1/events" + path)
        .with(user("manager").authorities(new SimpleGrantedAuthority("events:manage")))
        .exchange();
  }

  @Test
  void aReplayHandlesEverythingAgain() throws Exception {
    var first = UUID.randomUUID();
    var second = UUID.randomUUID();
    var bad = UUID.randomUUID();
    send(first, "works");
    send(bad, "fails");
    send(second, "works");
    send(second, "works");
    inbox.receive(effects, received(first, "works"));
    inbox.receive(effects, received(UUID.randomUUID(), "works"));

    assertThat(replay.rebuild(NAME)).isEqualTo(new EventReplay.Result(4, 1));
    assertThat(effects.saved()).containsExactlyInAnyOrder(first, second);

    effects.bug = false;
    assertThat(replay.rebuild(NAME)).isEqualTo(new EventReplay.Result(4, 0));
    assertThat(effects.saved()).containsExactlyInAnyOrder(first, bad, second);

    inbox.receive(effects, received(first, "works"));
    assertThat(effects.saved()).hasSize(3);
  }

  @Test
  void aReplayThatFailsChangesNothing() throws Exception {
    var old = UUID.randomUUID();
    inbox.receive(effects, received(old, "works"));
    send(UUID.randomUUID(), "works");
    effects.outage = true;

    assertThatExceptionOfType(DataAccessResourceFailureException.class)
        .isThrownBy(() -> replay.rebuild(NAME));

    assertThat(effects.saved()).containsExactly(old);
    assertThatExceptionOfType(NotFoundException.class).isThrownBy(() -> replay.rebuild("unknown"));
  }

  @Test
  void newEventsWaitForTheReplay() throws Exception {
    var id = UUID.randomUUID();
    CompletableFuture<Void> receiving =
        transaction.execute(status -> {
          inbox.stopOthers(effects);
          var future =
              CompletableFuture.runAsync(() -> inbox.receive(effects, received(id, "works")));
          await(() ->
              jdbc.sql("SELECT count(*) FROM pg_locks WHERE locktype = 'advisory' AND NOT granted")
                      .query(Long.class)
                      .single()
                  == 1);
          assertThat(future).isNotDone();
          return future;
        });

    receiving.get(10, TimeUnit.SECONDS);
    assertThat(effects.saved()).containsExactly(id);
  }

  @Test
  void kafkaKeepsEventsForever() throws Exception {
    try (var client = Admin.create(admin.getConfigurationProperties())) {
      var topic = new ConfigResource(ConfigResource.Type.TOPIC, "atlas.orders");
      assertThat(
              client
                  .describeConfigs(List.of(topic))
                  .all()
                  .get()
                  .get(topic)
                  .get("retention.ms")
                  .value())
          .isEqualTo("-1");
    }
  }

  private long waiting() {
    return monitor.status().consumers().stream()
        .filter(consumer -> consumer.name().equals(NAME))
        .findFirst()
        .orElseThrow()
        .waiting();
  }

  private void send(UUID id, String type) throws Exception {
    var event = new OutboxEvent(0, id, TOPIC, "key", type, "{}", "request-1", null, Instant.now());
    var message = event.toRecord();
    // Always the same partition, so that the events arrive in this order.
    kafka.send(new ProducerRecord<>(TOPIC, 0, "key", message.value(), message.headers())).get();
  }

  private static ConsumerRecord<String, String> received(UUID id, String type) {
    var message = new ConsumerRecord<>(TOPIC, 0, 0, "key", "{}");
    message.headers().add("ce_id", id.toString().getBytes(UTF_8));
    message.headers().add("ce_type", type.getBytes(UTF_8));
    message.headers().add("ce_time", "2026-12-01T10:00:00Z".getBytes(UTF_8));
    message.headers().add("ce_correlationid", "request-1".getBytes(UTF_8));
    return message;
  }

  private static void await(BooleanSupplier condition) {
    Instant end = Instant.now().plus(Duration.ofSeconds(30));
    while (!condition.getAsBoolean()) {
      assertThat(Instant.now()).as("time limit").isBefore(end);
      try {
        Thread.sleep(50);
      } catch (InterruptedException e) {
        throw new IllegalStateException(e);
      }
    }
  }
}
