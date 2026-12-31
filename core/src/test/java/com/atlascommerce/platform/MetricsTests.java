package com.atlascommerce.platform;

import static org.assertj.core.api.Assertions.assertThat;

import com.atlascommerce.TestcontainersConfiguration;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Tags;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.boot.health.registry.HealthContributorRegistry;
import org.springframework.boot.health.registry.ReactiveHealthContributorRegistry;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.transaction.support.TransactionTemplate;

@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class MetricsTests {

  private record Happened(UUID key, String type) implements DomainEvent {

    @Override
    public String topic() {
      return "atlas.orders";
    }
  }

  @Autowired private MeterRegistry metrics;
  @Autowired private MeasurementJob job;
  @Autowired private EventOutbox outbox;
  @Autowired private EventRelay relay;
  @Autowired private JdbcClient jdbc;
  @Autowired private MockMvcTester mvc;
  @Autowired private TransactionTemplate transaction;
  @Autowired private HealthContributorRegistry health;
  @Autowired private ObjectProvider<ReactiveHealthContributorRegistry> reactiveHealth;

  private final String type = "test." + UUID.randomUUID();

  @BeforeEach
  void sendEventsOfOtherTests() {
    relay.sendNew();
  }

  @Test
  void countsAnEventWhenItIsSaved() {
    transaction.executeWithoutResult(status -> {
      outbox.publish(new Happened(UUID.randomUUID(), type));
      status.setRollbackOnly();
    });
    assertThat(metrics.find("atlas.events").tag("type", type).counter()).isNull();

    transaction.executeWithoutResult(
        status -> outbox.publish(new Happened(UUID.randomUUID(), type)));

    assertThat(metrics.get("atlas.events").tag("type", type).counter().count()).isEqualTo(1);
  }

  @Test
  void showsHowLongEventsWaitForKafka() {
    job.measureAll();
    assertThat(gauge("atlas.outbox.delay.seconds")).isZero();

    transaction.executeWithoutResult(
        status -> outbox.publish(new Happened(UUID.randomUUID(), type)));
    jdbc.sql(
            """
            UPDATE platform.outbox_event SET occurred_at = now() - interval '10 minutes'
            WHERE type = ?
            """)
        .param(type)
        .update();
    job.measureAll();

    assertThat(gauge("atlas.outbox.delay.seconds")).isBetween(590.0, 700.0);
  }

  @Test
  void showsDeadLettersOfEachConsumer() {
    var letters = metrics.get("atlas.dead.letters").tag("consumer", "reporting").gauge();
    job.measureAll();
    double before = letters.value();

    UUID id = UUID.randomUUID();
    jdbc.sql(
            """
            INSERT INTO platform.dead_letter (id, consumer, topic, partition, "offset", error)
            VALUES (?, 'reporting', 'atlas.orders', 0, 999999, 'Test')
            """)
        .param(id)
        .update();
    try {
      job.measureAll();
      assertThat(letters.value()).isEqualTo(before + 1);
    } finally {
      jdbc.sql("DELETE FROM platform.dead_letter WHERE id = ?").param(id).update();
    }
  }

  @Test
  void showsNoOldNumberWhenAQuestionFails() {
    var registry = new SimpleMeterRegistry();
    var answer = new AtomicReference<Supplier<Number>>(() -> 7);
    Measured measured =
        () ->
            List.of(
                new Measurement("first", "", () -> answer.get().get()),
                new Measurement("second", "", () -> 1));
    var measurements = new MeasurementJob(List.of(measured), registry);
    assertThat(registry.get("first").gauge().value()).as("not asked yet").isNaN();

    measurements.measureAll();
    assertThat(registry.get("first").gauge().value()).isEqualTo(7);

    answer.set(() -> {
      throw new IllegalStateException("Down");
    });
    measurements.measureAll();
    assertThat(registry.get("first").gauge().value()).isNaN();
    assertThat(registry.get("second").gauge().value()).as("the others go on").isEqualTo(1);
  }

  @Test
  void showsWhichDependencyIsDown() {
    HealthIndicator down = () -> Health.down().build();
    job.measureAll();
    assertThat(dependency("kafka")).isEqualTo(1);
    assertThat(dependency("db")).isEqualTo(1);

    health.registerContributor("mail", down);
    try {
      var registry = new SimpleMeterRegistry();
      new MeasurementJob(List.of(new DependencyMonitor(health, reactiveHealth)), registry)
          .measureAll();
      var mail = registry.get("atlas.dependency.up").tags(Tags.of("dependency", "mail")).gauge();
      assertThat(mail.value()).isZero();

      assertThat(mvc.get().uri("/actuator/health"))
          .hasStatus(503)
          .bodyJson()
          .extractingPath("$.components.kafka.status")
          .isEqualTo("UP");
      assertThat(mvc.get().uri("/actuator/health/readiness")).as("takes requests").hasStatusOk();
      assertThat(mvc.get().uri("/actuator/health/liveness")).as("needs no restart").hasStatusOk();
    } finally {
      health.unregisterContributor("mail");
    }
  }

  @Test
  void countsRequestsByTheirTime() {
    assertThat(mvc.get().uri("/api/v1/orders")).hasStatus(401);

    assertThat(metrics.get("http.server.requests").tag("status", "401").timer().takeSnapshot())
        .extracting(found -> found.histogramCounts().length)
        .isEqualTo(9);
  }

  private double gauge(String name) {
    return metrics.get(name).gauge().value();
  }

  private double dependency(String name) {
    return metrics.get("atlas.dependency.up").tag("dependency", name).gauge().value();
  }
}
