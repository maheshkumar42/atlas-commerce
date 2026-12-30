package com.atlascommerce.payments.internal.application;

import com.atlascommerce.payments.internal.domain.Operation;
import com.atlascommerce.payments.internal.domain.Payment;
import com.atlascommerce.payments.internal.domain.PaymentState;
import com.atlascommerce.payments.internal.domain.Refund;
import com.atlascommerce.platform.Money;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * A payment with everything that happened to it. It never contains the payment token.
 *
 * @param authorizationId the provider's ID, for questions to the provider
 * @param refundable how much can still be refunded
 */
public record PaymentView(
    UUID orderId,
    PaymentState state,
    Money amount,
    Money refundable,
    String authorizationId,
    Instant createdAt,
    List<Operation> operations,
    List<RefundView> refunds) {

  static PaymentView of(Payment payment, List<Refund> refunds) {
    return new PaymentView(
        payment.getOrderId(),
        payment.getState(),
        payment.getAmount(),
        payment.getRefundable(),
        payment.getAuthorizationId(),
        payment.getCreatedAt(),
        payment.getOperations(),
        refunds.stream().map(RefundView::of).toList());
  }
}
