package com.atlascommerce.fulfillment.internal.domain;

import java.util.Set;

/** The states and allowed changes described in docs/state-machines.md. */
public enum ShipmentState {
  REQUESTED,
  PICKING,
  PACKED,
  READY_TO_SHIP,
  SHIPPED,
  DELIVERED,
  DELIVERY_FAILED,
  CANCELLED;

  boolean canBecome(ShipmentState next) {
    return allowedNext().contains(next);
  }

  private Set<ShipmentState> allowedNext() {
    return switch (this) {
      case REQUESTED -> Set.of(PICKING, CANCELLED);
      case PICKING -> Set.of(PACKED, CANCELLED);
      case PACKED -> Set.of(READY_TO_SHIP, CANCELLED);
      case READY_TO_SHIP -> Set.of(SHIPPED);
      case SHIPPED -> Set.of(DELIVERED, DELIVERY_FAILED);
      case DELIVERED, DELIVERY_FAILED, CANCELLED -> Set.of();
    };
  }
}
