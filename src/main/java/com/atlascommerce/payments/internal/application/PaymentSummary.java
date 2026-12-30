package com.atlascommerce.payments.internal.application;

import com.atlascommerce.payments.internal.domain.Payment;
import com.atlascommerce.payments.internal.domain.PaymentState;
import com.atlascommerce.platform.Money;
import java.time.Instant;
import java.util.UUID;

/** A payment in a list. */
public record PaymentSummary(
    UUID orderId, PaymentState state, Money amount, Money refundTotal, Instant createdAt) {

  static PaymentSummary of(Payment payment) {
    return new PaymentSummary(
        payment.getOrderId(),
        payment.getState(),
        payment.getAmount(),
        payment.getRefundTotal(),
        payment.getCreatedAt());
  }
}
