package com.atlascommerce.inventory.internal.domain;

import java.time.Instant;
import java.util.UUID;

/** One line of the stock ledger: what changed, why, and the totals right after the change. */
public record StockMovement(
    long id,
    UUID operationId,
    UUID warehouseId,
    String sku,
    StockChange.Type type,
    long onHandChange,
    long reservedChange,
    long onHandAfter,
    long reservedAfter,
    String reason,
    Instant createdAt) {

  /** Tells whether this movement is the result of exactly this request. */
  public boolean isResultOf(StockChange change) {
    return new StockChange(operationId, warehouseId, sku, type, onHandChange, reason)
        .equals(change);
  }
}
