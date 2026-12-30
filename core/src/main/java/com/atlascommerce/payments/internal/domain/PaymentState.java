package com.atlascommerce.payments.internal.domain;

import java.util.Set;

/** The states and allowed changes described in docs/state-machines.md. */
public enum PaymentState {
  AUTHORIZATION_PENDING,
  AUTHORIZED,
  DECLINED,
  CAPTURE_PENDING,
  CAPTURED,
  CAPTURE_FAILED,
  VOID_PENDING,
  VOIDED,
  PARTIALLY_REFUNDED,
  REFUNDED;

  boolean canBecome(PaymentState next) {
    return allowedNext().contains(next);
  }

  private Set<PaymentState> allowedNext() {
    return switch (this) {
      case AUTHORIZATION_PENDING -> Set.of(AUTHORIZED, DECLINED);
      case AUTHORIZED -> Set.of(CAPTURE_PENDING, VOID_PENDING);
      case CAPTURE_PENDING -> Set.of(CAPTURED, CAPTURE_FAILED);
      case CAPTURE_FAILED -> Set.of(CAPTURE_PENDING, VOID_PENDING);
      case VOID_PENDING -> Set.of(VOIDED);
      case CAPTURED -> Set.of(PARTIALLY_REFUNDED, REFUNDED);
      case PARTIALLY_REFUNDED -> Set.of(REFUNDED);
      case DECLINED, VOIDED, REFUNDED -> Set.of();
    };
  }
}
