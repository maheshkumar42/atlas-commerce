package com.atlascommerce.inventory;

import java.util.UUID;

/** How many units of a product are in one warehouse, and how many of them are for orders. */
public record StockLevel(
    String sku,
    UUID warehouseId,
    String warehouseCode,
    String warehouseName,
    long onHand,
    long reserved) {}
