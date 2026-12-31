package com.atlascommerce.inventory.internal.domain;

/** The states and allowed changes described in docs/state-machines.md. */
public enum ReservationState {
  ACTIVE,
  CONFIRMED,
  RELEASED,
  EXPIRED,
  CONSUMED;

  boolean canBecome(ReservationState next) {
    return switch (this) {
      case ACTIVE -> next == CONFIRMED || next == RELEASED || next == EXPIRED;
      case CONFIRMED -> next == RELEASED || next == CONSUMED;
      case RELEASED, EXPIRED, CONSUMED -> false;
    };
  }
}
