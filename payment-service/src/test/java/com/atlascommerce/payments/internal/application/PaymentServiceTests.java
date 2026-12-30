package com.atlascommerce.payments.internal.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;

import com.atlascommerce.PaymentServiceTestConfiguration;
import com.atlascommerce.PaymentSimulatorProcess;
import com.atlascommerce.payments.PaymentStatus;
import com.atlascommerce.payments.Payments;
import com.atlascommerce.platform.Money;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;

/** Uses the real simulator over HTTP. */
@SpringBootTest
@Import(PaymentServiceTestConfiguration.class)
class PaymentServiceTests {

  private static final Money AMOUNT = Money.usd(new BigDecimal("49.19"));

  @Autowired private Payments payments;
  @Autowired private JdbcClient jdbc;
  @Autowired private TransactionTemplate transaction;

  private final UUID orderId = UUID.randomUUID();
  private UUID attempt = UUID.randomUUID();

  @Test
  void holdsTheMoneyOnce() {
    assertThat(authorize("tok_approved")).isEqualTo(PaymentStatus.AUTHORIZED);
    assertThat(authorize("tok_approved")).isEqualTo(PaymentStatus.AUTHORIZED);

    assertThat(records()).containsOnlyOnce("\"amount\": 49.19, \"state\": \"HELD\"");
    assertThat(operations()).containsExactly("AUTHORIZE SUCCEEDED");
  }

  @Test
  void remembersADecline() {
    assertThat(authorize("tok_declined")).isEqualTo(PaymentStatus.DECLINED);
    assertThat(authorize("tok_approved")).isEqualTo(PaymentStatus.DECLINED);

    assertThat(payments.cancel(orderId, AMOUNT)).isTrue();
    assertThat(records()).isEqualTo("[]");
  }

  @ParameterizedTest
  @ValueSource(strings = {"tok_unavailable", "tok_lost_response", "tok_slow"})
  void withoutAnAnswerTheResultIsUnknownUntilWeAskAgain(String token) {
    assertThat(authorize(token)).isEqualTo(PaymentStatus.UNKNOWN);
    assertThat(operations()).containsExactly("AUTHORIZE PENDING");

    assertThat(authorize(token)).isEqualTo(PaymentStatus.AUTHORIZED);
    assertThat(records()).containsOnlyOnce("HELD");
    assertThat(operations()).containsExactly("AUTHORIZE SUCCEEDED");
  }

  @Test
  void requestsAtTheSameTimeHoldTheMoneyOnce() throws Exception {
    var ready = new CyclicBarrier(10);
    Callable<PaymentStatus> task =
        () -> {
          ready.await();
          return authorize("tok_approved");
        };

    try (var executor = Executors.newFixedThreadPool(10)) {
      var results = new ArrayList<PaymentStatus>();
      for (var future : executor.invokeAll(Collections.nCopies(10, task))) {
        results.add(future.get());
      }
      assertThat(results).containsOnly(PaymentStatus.AUTHORIZED);
    }
    assertThat(records()).containsOnlyOnce("HELD");
  }

  @Test
  void cancellingReleasesTheMoneyOnce() {
    authorize("tok_approved");

    assertThat(payments.cancel(orderId, AMOUNT)).isTrue();
    assertThat(payments.cancel(orderId, AMOUNT)).isTrue();

    assertThat(records()).contains("VOIDED").doesNotContain("HELD");
    assertThat(operations()).containsExactly("AUTHORIZE SUCCEEDED", "VOID SUCCEEDED");
    assertThat(authorize("tok_approved")).isEqualTo(PaymentStatus.CANCELLED);
  }

  @Test
  void aCancelledPaymentCanNeverStart() {
    assertThat(payments.cancel(orderId, AMOUNT)).isTrue();

    assertThat(authorize("tok_approved")).isEqualTo(PaymentStatus.CANCELLED);
    assertThat(records()).isEqualTo("[]");
  }

  @Test
  void aLostAnswerToAVoidIsFinishedLater() {
    authorize("tok_void_lost");

    assertThat(payments.cancel(orderId, AMOUNT)).isFalse();
    assertThat(operations()).containsExactly("AUTHORIZE SUCCEEDED", "VOID PENDING");
    assertThat(payments.cancel(orderId, AMOUNT)).isTrue();
  }

  @Test
  void takesTheMoneyOnce() {
    authorize("tok_approved");

    assertThat(payments.capture(orderId, attempt)).isEqualTo(PaymentStatus.CAPTURED);
    assertThat(payments.capture(orderId, attempt)).isEqualTo(PaymentStatus.CAPTURED);

    assertThat(records()).containsOnlyOnce("CAPTURED");
    assertThat(operations()).containsExactly("AUTHORIZE SUCCEEDED", "CAPTURE SUCCEEDED");
    assertThatIllegalStateException().isThrownBy(() -> payments.cancel(orderId, AMOUNT));
  }

  @Test
  void aLostAnswerToACaptureIsFinishedLater() {
    authorize("tok_capture_lost");

    assertThat(payments.capture(orderId, attempt)).isEqualTo(PaymentStatus.UNKNOWN);
    assertThat(payments.capture(orderId, attempt)).isEqualTo(PaymentStatus.CAPTURED);

    assertThat(operations()).containsExactly("AUTHORIZE SUCCEEDED", "CAPTURE SUCCEEDED");
  }

  @Test
  void aRefusedCaptureCanBeTriedAgainOrCancelled() {
    authorize("tok_capture_declined");
    assertThat(payments.capture(orderId, attempt)).isEqualTo(PaymentStatus.DECLINED);
    assertThat(payments.capture(orderId, attempt)).isEqualTo(PaymentStatus.DECLINED);
    attempt = UUID.randomUUID();
    assertThat(payments.capture(orderId, attempt)).isEqualTo(PaymentStatus.CAPTURED);

    UUID other = UUID.randomUUID();
    payments.authorize(other, AMOUNT, "tok_capture_declined");
    attempt = UUID.randomUUID();
    payments.capture(other, attempt);
    assertThat(payments.cancel(other, AMOUNT)).isTrue();
    assertThat(payments.capture(other, attempt)).isEqualTo(PaymentStatus.CANCELLED);
    assertThat(PaymentSimulatorProcess.recordsOf(other.toString())).contains("VOIDED");
  }

  @ParameterizedTest
  @ValueSource(strings = {"tok_refund_lost", "tok_refund_declined"})
  void refundsTheRestOnce(String token) {
    authorize(token);
    payments.capture(orderId, attempt);

    payments.refundRest(orderId, "Test");
    payments.refundRest(orderId, "Test");

    assertThat(
            jdbc.sql(
                    """
                    SELECT r.amount FROM payments.refund r
                    JOIN payments.payment p ON p.id = r.payment_id WHERE p.order_id = ?
                    """)
                .param(orderId)
                .query(BigDecimal.class)
                .list())
        .containsExactly(AMOUNT.amount());
  }

  @Test
  void onlyAnAuthorizedPaymentCanBeCaptured() {
    authorize("tok_declined");

    assertThatIllegalStateException().isThrownBy(() -> payments.capture(orderId, attempt));
  }

  @Test
  void neverCallsTheProviderInsideATransaction() {
    assertThatIllegalStateException()
        .isThrownBy(() -> transaction.execute(status -> authorize("tok_approved")));
    assertThatIllegalStateException()
        .isThrownBy(() -> transaction.execute(status -> payments.cancel(orderId, AMOUNT)));
  }

  private PaymentStatus authorize(String token) {
    return payments.authorize(orderId, AMOUNT, token);
  }

  private String records() {
    return PaymentSimulatorProcess.recordsOf(orderId.toString());
  }

  private List<String> operations() {
    return jdbc.sql(
            """
            SELECT o.type || ' ' || o.result FROM payments.payment_operation o
            JOIN payments.payment p ON p.id = o.payment_id
            WHERE p.order_id = ? ORDER BY o.position
            """)
        .param(orderId)
        .query(String.class)
        .list();
  }
}
