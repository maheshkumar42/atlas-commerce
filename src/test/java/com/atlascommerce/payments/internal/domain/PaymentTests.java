package com.atlascommerce.payments.internal.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;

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
  void neverAssumesThatARefusedVoidReleasedTheMoney() {
    var payment = Payment.authorizing(UUID.randomUUID(), AMOUNT, "tok_approved");
    payment.succeeded(payment.getPendingOperation().orElseThrow().key(), "auth_1");
    payment.startVoiding();
    UUID key = payment.getPendingOperation().orElseThrow().key();

    assertThatIllegalStateException().isThrownBy(() -> payment.declined(key, "refused"));
    assertThat(payment.getState()).isEqualTo(PaymentState.VOID_PENDING);
  }
}
