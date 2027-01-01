package com.atlascommerce.payments.internal.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;

import com.atlascommerce.platform.ConflictException;
import com.atlascommerce.platform.Money;
import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class PaymentTests {

  private static final Money AMOUNT = Money.usd(new BigDecimal("16.79"));

  @ParameterizedTest
  @CsvSource({
    "AUTHORIZATION_PENDING, AUTHORIZED DECLINED",
    "AUTHORIZED,            CAPTURE_PENDING VOID_PENDING",
    "DECLINED,              ''",
    "CAPTURE_PENDING,       CAPTURED CAPTURE_FAILED",
    "CAPTURED,              PARTIALLY_REFUNDED REFUNDED",
    "CAPTURE_FAILED,        CAPTURE_PENDING VOID_PENDING",
    "VOID_PENDING,          VOIDED",
    "VOIDED,                ''",
    "PARTIALLY_REFUNDED,    REFUNDED",
    "REFUNDED,              ''",
  })
  void allowsOnlyTheDocumentedChanges(PaymentState state, String allowed) {
    for (PaymentState next : PaymentState.values()) {
      assertThat(state.canBecome(next))
          .as("%s to %s", state, next)
          .isEqualTo(List.of(allowed.split(" ")).contains(next.name()));
    }
  }

  @Test
  void savesTheAnswerOfEachOperationOnce() {
    var payment = Payment.authorizing(UUID.randomUUID(), AMOUNT, "tok_approved");
    UUID key = payment.getPendingOperation().orElseThrow().key();

    payment.succeeded(key, "auth_1");
    payment.succeeded(key, "auth_2");
    payment.declined(key, "too late");

    assertThat(payment.getState()).isEqualTo(PaymentState.AUTHORIZED);
    assertThat(payment.getAuthorizationId()).isEqualTo("auth_1");
    assertThat(payment.getPendingOperation()).isEmpty();
    assertThat(payment.getOperations().getFirst().finishedAt()).isNotNull();
  }

  @Test
  void deletesTheTokenWhenTheResultIsKnown() {
    var approved = Payment.authorizing(UUID.randomUUID(), AMOUNT, "tok_approved");
    approved.succeeded(approved.getPendingOperation().orElseThrow().key(), "auth_1");
    var declined = Payment.authorizing(UUID.randomUUID(), AMOUNT, "tok_declined");
    declined.declined(declined.getPendingOperation().orElseThrow().key(), "card_declined");

    assertThat(approved.getToken()).isNull();
    assertThat(declined.getToken()).isNull();
  }

  @Test
  void refundsNeverExceedTheCapturedAmount() {
    var payment = captured();

    payment.requestRefund(usd("10.00"));
    assertThat(payment.getRefundable()).isEqualTo(usd("6.79"));
    assertThatExceptionOfType(ConflictException.class)
        .isThrownBy(() -> payment.requestRefund(usd("6.80")))
        .satisfies(e -> assertThat(e.details()).containsEntry("refundable", usd("6.79")));

    payment.refundFailed(usd("10.00"));
    payment.requestRefund(AMOUNT);
    assertThat(payment.getRefundable()).isEqualTo(Money.ZERO);
  }

  @Test
  void isRefundedOnlyWhenAllTheMoneyIsBack() {
    var payment = captured();
    payment.requestRefund(usd("10.00"));
    payment.requestRefund(usd("6.79"));

    payment.refundSucceeded(usd("6.79"));
    assertThat(payment.getState()).isEqualTo(PaymentState.PARTIALLY_REFUNDED);
    payment.refundSucceeded(AMOUNT);
    assertThat(payment.getState()).isEqualTo(PaymentState.REFUNDED);
  }

  @Test
  void onlyCapturedMoneyCanBeRefunded() {
    var payment = authorized();

    assertThatExceptionOfType(ConflictException.class)
        .isThrownBy(() -> payment.requestRefund(usd("1.00")));
  }

  @Test
  void aNewCaptureAfterARefusalUsesANewKey() {
    var payment = authorized();
    payment.startCapturing(UUID.randomUUID());
    UUID first = payment.getPendingOperation().orElseThrow().key();
    payment.declined(first, "bank_refused");
    assertThat(payment.getState()).isEqualTo(PaymentState.CAPTURE_FAILED);

    payment.startCapturing(UUID.randomUUID());

    assertThat(payment.getPendingOperation().orElseThrow().key()).isNotEqualTo(first);
  }

  @Test
  void asksWithTheSameKeysAfterTheDatabaseForgotThePayment() {
    var order = UUID.randomUUID();

    assertThat(keys(order)).isEqualTo(keys(order)).doesNotHaveDuplicates();
    assertThat(keys(order)).doesNotContainAnyElementsOf(keys(UUID.randomUUID()));
  }

  private static List<UUID> keys(UUID order) {
    var payment = Payment.authorizing(order, AMOUNT, "tok_approved");
    payment.succeeded(payment.getPendingOperation().orElseThrow().key(), "auth_1");
    payment.startVoiding();
    return payment.getOperations().stream().map(Operation::key).toList();
  }

  @Test
  void neverAssumesThatARefusedVoidReleasedTheMoney() {
    var payment = authorized();
    payment.startVoiding();
    UUID key = payment.getPendingOperation().orElseThrow().key();

    assertThatIllegalStateException().isThrownBy(() -> payment.declined(key, "refused"));
    assertThat(payment.getState()).isEqualTo(PaymentState.VOID_PENDING);
  }

  private static Payment authorized() {
    var payment = Payment.authorizing(UUID.randomUUID(), AMOUNT, "tok_approved");
    payment.succeeded(payment.getPendingOperation().orElseThrow().key(), "auth_1");
    return payment;
  }

  private static Payment captured() {
    var payment = authorized();
    payment.startCapturing(UUID.randomUUID());
    payment.succeeded(payment.getPendingOperation().orElseThrow().key(), "auth_1");
    return payment;
  }

  private static Money usd(String amount) {
    return Money.usd(new BigDecimal(amount));
  }
}
