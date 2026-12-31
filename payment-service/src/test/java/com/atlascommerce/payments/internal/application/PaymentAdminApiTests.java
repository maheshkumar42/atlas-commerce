package com.atlascommerce.payments.internal.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;

import com.atlascommerce.PaymentServiceTestConfiguration;
import com.atlascommerce.PaymentSimulatorProcess;
import com.atlascommerce.payments.Payments;
import com.atlascommerce.payments.internal.domain.Discrepancy;
import com.atlascommerce.payments.internal.domain.Discrepancy.Type;
import com.atlascommerce.platform.AuditLog;
import com.atlascommerce.platform.Money;
import com.jayway.jsonpath.JsonPath;
import java.io.UnsupportedEncodingException;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/** Refunds and reconciliation, with the real simulator. */
@SpringBootTest
@AutoConfigureMockMvc
@Import(PaymentServiceTestConfiguration.class)
class PaymentAdminApiTests {

  private static final Money AMOUNT = Money.usd(new BigDecimal("49.19"));

  @Autowired private MockMvcTester mvc;
  @Autowired private Payments payments;
  @Autowired private PaymentProvider provider;
  @Autowired private PaymentJobs jobs;
  @Autowired private ReconciliationService reconciliation;
  @Autowired private AuditLog audit;
  @Autowired private PaymentMeasurements measurements;
  @Autowired private JdbcClient jdbc;

  private final UUID orderId = UUID.randomUUID();
  private final UUID key = UUID.randomUUID();

  @Test
  void returnsMoneyInParts() {
    capture("tok_approved");

    var first = refund(key, "10.00");
    assertThat(first).hasStatus(HttpStatus.CREATED);
    assertThat(this.<String>read(first, "$.state")).isEqualTo("SUCCEEDED");
    assertThat(this.<String>read(payment(), "$.state")).isEqualTo("PARTIALLY_REFUNDED");
    assertThat(this.<Double>read(payment(), "$.refundable.amount")).isEqualTo(39.19);

    refund(UUID.randomUUID(), "39.19");
    assertThat(this.<String>read(payment(), "$.state")).isEqualTo("REFUNDED");
    assertThat(this.<List<String>>read(payment(), "$.operations[*].type"))
        .containsExactly("AUTHORIZE", "CAPTURE");
    assertThat(this.<Integer>read(payment(), "$.refunds.length()")).isEqualTo(2);
    assertThat(records()).contains("\"refunded\": 49.19");
    assertThat(audit.find(null, orderId.toString(), Long.MAX_VALUE))
        .extracting(entry -> entry.details())
        .containsExactly("39.19 USD: Damaged", "10.00 USD: Damaged");
    assertThat(events())
        .containsExactly(
            "payment.authorized.v1",
            "payment.captured.v1",
            "payment.refunded.v1",
            "payment.refunded.v1");
  }

  @Test
  void repeatingARequestRefundsOnce() throws Exception {
    capture("tok_approved");

    var results = tenAtTheSameTime(() -> refund(key, "10.00"));

    assertThat(results).allMatch(result -> result.getResponse().getStatus() == 201);
    assertThat(results.stream().map(result -> this.<String>read(result, "$.id")).distinct())
        .hasSize(1);
    assertThat(records()).contains("\"refunded\": 10.00");
    assertThat(refund(key, "11.00")).hasStatus(HttpStatus.CONFLICT);
  }

  @Test
  void refundsAtTheSameTimeNeverReturnTooMuch() throws Exception {
    capture("tok_approved");

    var results = tenAtTheSameTime(() -> refund(UUID.randomUUID(), "20.00"));

    assertThat(results.stream().filter(result -> result.getResponse().getStatus() == 201))
        .hasSize(2);
    assertThat(results.stream().filter(result -> result.getResponse().getStatus() == 409))
        .hasSize(8);
    assertThat(records()).contains("\"refunded\": 40.00");
    var tooMuch = refund(UUID.randomUUID(), "9.20");
    assertThat(this.<Double>read(tooMuch, "$.refundable.amount")).isEqualTo(9.19);
    assertThatExceptionOfType(DataIntegrityViolationException.class)
        .as("the database checks it too")
        .isThrownBy(() -> update("refund_total = amount + 0.01"));
  }

  /** Another copy of this service has just started the job. */
  @Test
  void onlyOneCopyComparesEachDay() {
    jdbc.sql(
            """
            INSERT INTO platform.job_lease (job, holder, expires_at)
            VALUES ('payment-reconciliation', gen_random_uuid(), now() + interval '1 minute')
            """)
        .update();
    int before = reports();
    jobs.reconcile();
    assertThat(reports()).isEqualTo(before);

    jdbc.sql("DELETE FROM platform.job_lease WHERE job = 'payment-reconciliation'").update();
    jobs.reconcile();
    assertThat(reports()).isEqualTo(before + 1);
  }

  private int reports() {
    return jdbc.sql("SELECT count(*) FROM payments.reconciliation").query(Integer.class).single();
  }

  @Test
  void aLostAnswerToARefundIsFinishedLater() {
    capture("tok_refund_lost");

    assertThat(this.<String>read(refund(key, "10.00"), "$.state")).isEqualTo("PENDING");
    assertThat(this.<String>read(payment(), "$.state")).isEqualTo("CAPTURED");
    assertThat(this.<Double>read(payment(), "$.refundable.amount")).isEqualTo(39.19);
    jobs.finishRefunds();
    assertThat(this.<String>read(payment(), "$.refunds[0].state"))
        .as("too early to ask again")
        .isEqualTo("PENDING");

    jdbc.sql(
            "UPDATE payments.refund SET next_attempt_at = now() - interval '1 minute' WHERE idempotency_key = ?")
        .param(key)
        .update();
    jobs.finishRefunds();

    assertThat(this.<String>read(payment(), "$.refunds[0].state")).isEqualTo("SUCCEEDED");
    assertThat(this.<String>read(payment(), "$.state")).isEqualTo("PARTIALLY_REFUNDED");
    assertThat(records()).contains("\"refunded\": 10.00");
  }

  @Test
  void aRefusedRefundMakesTheMoneyAvailableAgain() {
    capture("tok_refund_declined");

    var refused = refund(key, "49.19");

    assertThat(this.<String>read(refused, "$.state")).isEqualTo("FAILED");
    assertThat(this.<String>read(refused, "$.failure")).isEqualTo("card_closed");
    assertThat(events()).containsExactly("payment.authorized.v1", "payment.captured.v1");
    assertThat(this.<String>read(payment(), "$.state")).isEqualTo("CAPTURED");
    assertThat(this.<Double>read(payment(), "$.refundable.amount")).isEqualTo(49.19);
  }

  @Test
  void refusesRefundsThatMakeNoSense() {
    assertThat(refund(key, "10.00")).hasStatus(HttpStatus.NOT_FOUND);
    payments.authorize(orderId, AMOUNT, "tok_approved");
    assertThat(refund(key, "10.00")).as("not captured").hasStatus(HttpStatus.CONFLICT);
    assertThat(refund(key, "0")).hasStatus(HttpStatus.BAD_REQUEST);
    assertThat(refund(key, "1.005")).hasStatus(HttpStatus.BAD_REQUEST);
  }

  @Test
  void listsPaymentsWithoutTheirTokens() {
    payments.authorize(orderId, AMOUNT, "tok_lost_response");

    var pending = send(HttpMethod.GET, "/payments?state=AUTHORIZATION_PENDING&size=1", "");

    assertThat(this.<String>read(pending, "$.items[0].orderId")).isEqualTo(orderId.toString());
    assertThat(payment()).bodyText().doesNotContain("tok_");
  }

  @Test
  void findsNothingWhenBothSidesAgree() {
    capture("tok_approved");
    refund(key, "10.00");
    UUID cancelled = UUID.randomUUID();
    payments.authorize(cancelled, AMOUNT, "tok_approved");
    payments.cancel(cancelled, AMOUNT);

    var result = reconciliation.run(laterToday());

    assertThat(result.compared()).isGreaterThanOrEqualTo(2);
    assertThat(result.discrepancies())
        .extracting(Discrepancy::orderId)
        .doesNotContain(orderId.toString(), cancelled.toString());
  }

  @Test
  void findsEveryKindOfDiscrepancy() {
    capture("tok_approved");
    assertThat(discrepancy()).isNull();

    update("state = 'AUTHORIZED'");
    assertThat(discrepancy()).isEqualTo(Type.DIFFERENT);
    update("state = 'PARTIALLY_REFUNDED', refund_total = 5");
    assertThat(discrepancy()).isEqualTo(Type.DIFFERENT);

    update("state = 'CAPTURED', refund_total = 0, authorization_id = 'auth_' || id");
    var result = reconciliation.run(laterToday());
    assertThat(measurements.measurements().getFirst().source().get())
        .isEqualTo(result.discrepancies().size());
    assertThat(result.discrepancies())
        .filteredOn(found -> found.orderId().equals(orderId.toString()))
        .extracting(Discrepancy::type)
        .containsExactlyInAnyOrder(Type.MISSING_AT_PROVIDER, Type.UNKNOWN_TO_US);
  }

  @Test
  void findsMoneyThatIsHeldForNothing() {
    provider.authorize(key, orderId, AMOUNT, "tok_approved");

    assertThat(discrepancy()).isEqualTo(Type.UNKNOWN_TO_US);
  }

  @Test
  void waitsAnHourBeforeItReportsAMissingAnswer() {
    payments.authorize(orderId, AMOUNT, "tok_lost_response");

    assertThat(discrepancy(Instant.now().plus(Duration.ofMinutes(50)))).isNull();
    assertThat(discrepancy(Instant.now().plus(Duration.ofMinutes(70)))).isEqualTo(Type.UNRESOLVED);
  }

  @Test
  void ignoresChangesOfTheLastMinutes() {
    provider.authorize(key, orderId, AMOUNT, "tok_approved");

    assertThat(discrepancy(Instant.now())).isNull();
  }

  @Test
  void savesEachReconciliation() {
    provider.authorize(key, orderId, AMOUNT, "tok_approved");
    UUID saved = reconciliation.run(laterToday()).id();

    var latest = send(HttpMethod.GET, "/payment-reconciliations", "");
    assertThat(this.<String>read(latest, "$[0].id")).isEqualTo(saved.toString());
    assertThat(send(HttpMethod.GET, "/payment-reconciliations/" + saved, ""))
        .bodyText()
        .contains(orderId.toString(), "UNKNOWN_TO_US");
    assertThat(send(HttpMethod.POST, "/payment-reconciliations", "")).hasStatus(HttpStatus.CREATED);
  }

  private void capture(String token) {
    payments.authorize(orderId, AMOUNT, token);
    payments.capture(orderId, UUID.randomUUID());
  }

  private Type discrepancy() {
    return discrepancy(laterToday());
  }

  /** Returns what is wrong with the order's payment, or null. */
  private Type discrepancy(Instant now) {
    return reconciliation.run(now).discrepancies().stream()
        .filter(found -> found.orderId().equals(orderId.toString()))
        .map(Discrepancy::type)
        .reduce((first, second) -> {
          throw new AssertionError("Both " + first + " and " + second);
        })
        .orElse(null);
  }

  /** So that the changes of this test are old enough to be compared. */
  private static Instant laterToday() {
    return Instant.now().plus(Duration.ofMinutes(50));
  }

  private MvcTestResult refund(UUID idempotencyKey, String amount) {
    return send(
        HttpMethod.POST,
        "/payments/" + orderId + "/refunds",
        "{\"amount\": %s, \"reason\": \"Damaged\"}".formatted(amount),
        idempotencyKey);
  }

  private MvcTestResult payment() {
    return send(HttpMethod.GET, "/payments/" + orderId, "");
  }

  private MvcTestResult send(HttpMethod method, String path, String body) {
    return send(method, path, body, UUID.randomUUID());
  }

  private MvcTestResult send(HttpMethod method, String path, String body, UUID idempotencyKey) {
    return mvc.method(method)
        .uri("/api/v1" + path)
        .with(user("admin").authorities(new SimpleGrantedAuthority("payments:manage")))
        .header("Idempotency-Key", idempotencyKey)
        .contentType(MediaType.APPLICATION_JSON)
        .content(body)
        .exchange();
  }

  /** Starts ten requests at the same moment, each in its own thread. */
  private static List<MvcTestResult> tenAtTheSameTime(Supplier<MvcTestResult> request)
      throws Exception {
    var ready = new CyclicBarrier(10);
    var tasks = new ArrayList<Callable<MvcTestResult>>();
    for (int i = 0; i < 10; i++) {
      tasks.add(() -> {
        ready.await();
        return request.get();
      });
    }
    try (var executor = Executors.newFixedThreadPool(10)) {
      var results = new ArrayList<MvcTestResult>();
      for (var future : executor.invokeAll(tasks)) {
        results.add(future.get());
      }
      return results;
    }
  }

  /** Returns the types of all events of the order, oldest first. */
  private List<String> events() {
    return jdbc.sql("SELECT type FROM platform.outbox_event WHERE key = ? ORDER BY position")
        .param(orderId.toString())
        .query(String.class)
        .list();
  }

  private void update(String changes) {
    jdbc.sql("UPDATE payments.payment SET " + changes + " WHERE order_id = ?")
        .param(orderId)
        .update();
  }

  private String records() {
    return PaymentSimulatorProcess.recordsOf(orderId.toString());
  }

  private <T> T read(MvcTestResult result, String path) {
    try {
      return JsonPath.read(result.getResponse().getContentAsString(), path);
    } catch (UnsupportedEncodingException e) {
      throw new IllegalStateException(e);
    }
  }
}
