package com.atlascommerce.inventory;

import java.util.List;

/** Lets other modules copy the stock numbers in small steps. */
public interface StockLevels {

  /**
   * Returns the next stock levels in a fixed order. Reading them blocks no order.
   *
   * @param previous the last one of the previous step, or null to start
   */
  List<StockLevel> findNext(StockLevel previous, int limit);
}
