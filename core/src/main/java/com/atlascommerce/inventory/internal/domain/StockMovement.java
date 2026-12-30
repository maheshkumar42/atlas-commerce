package com.atlascommerce.inventory.internal.domain;

import java.time.Instant;
import java.util.UUID;

/**
 * One line of the stock ledger: what changed, why, and the totals right after the change.
 *
 * @param operationId the manual operation that caused it, or null
 * @param reservationId the reservation that caused it, or null
 */
public record StockMovement(
    long id,
    UUID operationId,
    UUID reservationId,
    UUID warehouseId,
    String sku,
    Type type,
    long onHandChange,
    long reservedChange,
    long onHandAfter,
    long reservedAfter,
    String reason,
    Instant createdAt) {

  public enum Type {
    RECEIVED,
    ADJUSTED,
    RESERVED,
    RELEASED,
    CONSUMED
  }

  /** Tells whether this movement is the result of exactly this request. */
  public boolean isResultOf(StockChange change) {
    return warehouseId.equals(change.warehouseId())
        && sku.equals(change.sku())
        && type.name().equals(change.type().name())
        && onHandChange == change.quantity()
        && reason.equals(change.reason());
  }
}
