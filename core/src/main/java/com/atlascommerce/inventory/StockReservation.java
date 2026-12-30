package com.atlascommerce.inventory;

import java.time.Instant;
import java.util.UUID;

/** Stock held for an order in one warehouse. */
public record StockReservation(UUID id, UUID orderId, UUID warehouseId, Instant expiresAt) {}
