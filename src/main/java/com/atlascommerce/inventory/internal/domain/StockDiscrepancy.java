package com.atlascommerce.inventory.internal.domain;

import java.util.UUID;

/**
 * Stock whose numbers do not agree.
 *
 * @param ledgerOnHand units on hand according to the ledger
 * @param ledgerReserved reserved units according to the ledger
 * @param heldByReservations units in active and confirmed reservations
 */
public record StockDiscrepancy(
    String sku,
    UUID warehouseId,
    long onHand,
    long ledgerOnHand,
    long reserved,
    long ledgerReserved,
    long heldByReservations) {}
