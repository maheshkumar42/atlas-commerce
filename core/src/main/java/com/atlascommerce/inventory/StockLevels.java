package com.atlascommerce.inventory;

import java.util.List;
import java.util.UUID;

/** Lets other modules copy the stock numbers in small steps. */
public interface StockLevels {

  /**
   * Returns the next stock levels in a fixed order. Reading them blocks no order.
   *
   * @param afterSku the product of the last one of the previous step, or null to start
   * @param afterWarehouseId the warehouse of that one, or null to start
   */
  List<StockLevel> findNext(String afterSku, UUID afterWarehouseId, int limit);
}
