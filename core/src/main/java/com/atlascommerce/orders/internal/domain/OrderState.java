package com.atlascommerce.orders.internal.domain;

import java.util.Set;

/** The states and allowed changes described in docs/state-machines.md. */
public enum OrderState {
  CREATED,
  INVENTORY_RESERVED,
  PAYMENT_AUTHORIZED,
  CONFIRMED,
  FULFILLMENT_PENDING,
  READY_TO_SHIP,
  SHIPPED,
  DELIVERED,
  DELIVERY_FAILED,
  CANCELLING,
  CANCELLED,
  REJECTED;

  boolean canBecome(OrderState next) {
    return allowedNext().contains(next);
  }

  /** Whether we still have to finish the purchase, without help from the customer. */
  boolean isBeingPlaced() {
    return this == CREATED || this == INVENTORY_RESERVED || this == PAYMENT_AUTHORIZED;
  }

  /** Whether the purchase, or its cancellation, still has to finish. */
  public boolean isUnfinished() {
    return isBeingPlaced() || this == CANCELLING;
  }

  boolean hasLeftTheWarehouse() {
    return this == SHIPPED || this == DELIVERED || this == DELIVERY_FAILED;
  }

  /** From READY_TO_SHIP on, the payment is being taken, so it is too late to simply cancel. */
  boolean canBeCancelled() {
    return this != READY_TO_SHIP && canBecome(CANCELLING);
  }

  private Set<OrderState> allowedNext() {
    return switch (this) {
      case CREATED -> Set.of(INVENTORY_RESERVED, REJECTED, CANCELLING);
      case INVENTORY_RESERVED -> Set.of(PAYMENT_AUTHORIZED, CANCELLING);
      case PAYMENT_AUTHORIZED -> Set.of(CONFIRMED, CANCELLING);
      case CONFIRMED -> Set.of(FULFILLMENT_PENDING, CANCELLING);
      case FULFILLMENT_PENDING -> Set.of(READY_TO_SHIP, CANCELLING);
      case READY_TO_SHIP -> Set.of(SHIPPED, CANCELLING);
      case SHIPPED -> Set.of(DELIVERED, DELIVERY_FAILED);
      case CANCELLING -> Set.of(CANCELLED);
      case DELIVERED, DELIVERY_FAILED, CANCELLED, REJECTED -> Set.of();
    };
  }
}
