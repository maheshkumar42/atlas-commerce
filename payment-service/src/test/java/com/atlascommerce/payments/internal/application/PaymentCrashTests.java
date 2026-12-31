package com.atlascommerce.payments.internal.application;

import static org.assertj.core.api.Assertions.assertThat;

import com.atlascommerce.Crashes;
import com.atlascommerce.PaymentServiceTestConfiguration;
import com.atlascommerce.PaymentSimulatorProcess;
import com.atlascommerce.payments.PaymentStatus;
import com.atlascommerce.payments.Payments;
import com.atlascommerce.platform.Money;
import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.util.StringUtils;

/**
 * Crashes the way of a payment at every possible point. Like the core, it then repeats the requests
 * until they have a result. Money always moves exactly once.
 */
@SpringBootTest
@Import({PaymentServiceTestConfiguration.class, PaymentCrashTests.Configuration.class})
class PaymentCrashTests {

  private static final Money AMOUNT = Money.usd(new BigDecimal("49.19"));

  private enum Story {
    TAKEN("tok_approved", "CAPTURED", 0, "authorized", "captured"),
    ANSWERS_LOST("tok_capture_lost", "CAPTURED", 0, "authorized", "captured"),
    REFUNDED("tok_refund_lost", "CAPTURED", 1, "authorized", "captured", "refunded"),
    CANCELLED("tok_void_lost", "VOIDED", 0, "authorized", "voided"),
    CANCELLED_WITHOUT_KNOWING("tok_lost_response", "VOIDED", 0, "authorized", "voided");

    private final String token;
    private final String money;
    private final int refunds;
    private final List<String> events;

    Story(String token, String money, int refunds, String... events) {
      this.token = token;
      this.money = money;
      this.refunds = refunds;
      this.events = List.of(events);
    }
  }

  @TestConfiguration(proxyBeanMethods = false)
  static class Configuration {

    @Bean
    static BeanPostProcessor crashes() {
      return Crashes.around(PaymentProvider.class);
    }
  }

  @Autowired private Payments payments;
  @Autowired private PaymentJobs jobs;
  @Autowired private JdbcClient jdbc;

  @ParameterizedTest
  @EnumSource
  void movesMoneyOnceWhereverItCrashes(Story story) throws Exception {
    int point = 0;
    boolean survived;
    do {
      point++;
      int crash = point;
      var passed = new AtomicInteger();
      var order = UUID.randomUUID();
      var attempt = UUID.randomUUID();
      survived =
          Crashes.survives(
              () -> passed.incrementAndGet() == crash, () -> run(story, order, attempt));
      run(story, order, attempt);
      check(story, order, story + " with a crash at point " + point);
    } while (!survived);

    // Fails if the crashes stop working, because then the test would prove nothing.
    assertThat(point).as("points where it can crash").isGreaterThan(10);
  }

  private Void run(Story story, UUID order, UUID attempt) {
    boolean cancel = story.money.equals("VOIDED");
    // Asks only once in the last story, so that the cancellation has to find out what happened.
    PaymentStatus status = payments.authorize(order, AMOUNT, story.token);
    for (int i = 0; i < 5 && status == PaymentStatus.UNKNOWN && !cancel; i++) {
      status = payments.authorize(order, AMOUNT, story.token);
    }
    if (cancel) {
      for (int i = 0; i < 5 && !payments.cancel(order, AMOUNT); i++) {
        // The provider has not answered yet.
      }
      return null;
    }
    for (int i = 0; i < 5 && payments.capture(order, attempt) != PaymentStatus.CAPTURED; i++) {
      // The provider has not answered yet.
    }
    if (story.refunds > 0) {
      payments.refundRest(order, "Test");
      // The first answer gets lost, so the job has to ask twice.
      for (int i = 0; i < 2; i++) {
        // Clearly in the past, because the clock of the database can be a little ahead of ours.
        jdbc.sql(
                """
                UPDATE payments.refund SET next_attempt_at = now() - interval '1 minute'
                WHERE state = 'PENDING'
                """)
            .update();
        jobs.finishRefunds();
      }
    }
    return null;
  }

  private void check(Story story, UUID order, String situation) {
    var records = PaymentSimulatorProcess.recordsOf(order.toString());
    assertThat(StringUtils.countOccurrencesOf(records, "\"amount\": 49.19"))
        .as(situation + ": payments at the provider")
        .isEqualTo(1);
    assertThat(records)
        .as(situation + ": money")
        .contains("\"state\": \"" + story.money + "\"")
        .contains("\"refunded\": " + (story.refunds > 0 ? "49.19" : "0.00"));
    assertThat(
            jdbc.sql(
                    """
                    SELECT type FROM platform.outbox_event
                    WHERE key = ? AND topic = 'atlas.payments' ORDER BY position
                    """)
                .param(order.toString())
                .query(String.class)
                .list())
        .as(situation + ": events")
        .isEqualTo(story.events.stream().map(event -> "payment." + event + ".v1").toList());
  }
}
