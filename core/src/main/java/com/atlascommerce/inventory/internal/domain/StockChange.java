package com.atlascommerce.inventory.internal.domain;

import java.util.UUID;

/**
 * A request to change the units on hand.
 *
 * @param operationId identifies the request, so that repeating it has no further effect
 * @param quantity units to add, or to remove when negative
 */
public record StockChange(
    UUID operationId, UUID warehouseId, String sku, Type type, long quantity, String reason) {

  public static final String SKU_FORMAT = "[A-Z0-9][A-Z0-9-]{2,39}";

  public enum Type {
    /** New units arrived, for example from a supplier. */
    RECEIVED,
    /** A correction, for example after counting or damage. */
    ADJUSTED
  }

  public StockChange {
    if (!sku.matches(SKU_FORMAT)) {
      throw new IllegalArgumentException("Invalid SKU: " + sku);
    }
    if (quantity == 0 || (type == Type.RECEIVED && quantity < 0)) {
      throw new IllegalArgumentException("Invalid quantity for " + type + ": " + quantity);
    }
    reason = reason.strip();
  }
}
