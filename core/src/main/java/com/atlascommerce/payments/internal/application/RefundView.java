package com.atlascommerce.payments.internal.application;

import com.atlascommerce.payments.internal.domain.Refund;
import com.atlascommerce.platform.Money;
import java.time.Instant;
import java.util.UUID;

/**
 * A refund, as the payment admin sees it.
 *
 * @param failure why the provider refused it, or null
 */
public record RefundView(
    UUID id, Money amount, String reason, Refund.State state, String failure, Instant requestedAt) {

  static RefundView of(Refund refund) {
    return new RefundView(
        refund.getId(),
        refund.getAmount(),
        refund.getReason(),
        refund.getState(),
        refund.getFailure(),
        refund.getCreatedAt());
  }
}
