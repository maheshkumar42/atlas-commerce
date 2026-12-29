package com.atlascommerce.inventory.internal.application;

import com.atlascommerce.inventory.internal.persistence.StockRepository.WarehouseStock;
import java.util.List;

/** The stock of one product: the totals, and the numbers for each warehouse. */
public record StockView(
    String sku, long onHand, long reserved, long available, List<WarehouseStock> warehouses) {

  static StockView of(String sku, List<WarehouseStock> warehouses) {
    long onHand = warehouses.stream().mapToLong(WarehouseStock::onHand).sum();
    long reserved = warehouses.stream().mapToLong(WarehouseStock::reserved).sum();
    return new StockView(sku, onHand, reserved, onHand - reserved, warehouses);
  }
}
