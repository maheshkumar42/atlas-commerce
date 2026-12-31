package com.atlascommerce.inventory;

import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Holds stock for orders. Every method is safe to repeat, and must be called outside a database
 * transaction, because it calls the inventory service.
 */
public interface StockReservations {

  /**
   * Holds every item in one warehouse for 15 minutes, or holds nothing.
   *
   * <p>If the order already has a reservation, that one is returned.
   *
   * @param quantities units per SKU
   * @return empty when no warehouse has every item
   */
  Optional<StockReservation> reserve(UUID orderId, Map<String, Integer> quantities);

  /** Finds a reservation, even if it has ended. */
  StockReservation get(UUID reservationId);

  /**
   * Keeps the stock until the order ships or is cancelled.
   *
   * @return false when the reservation has already expired or been released
   */
  boolean confirm(UUID reservationId);

  /** Makes the stock available again, for example after a cancellation. */
  void release(UUID reservationId);

  /** Removes the units from stock because they have left the warehouse. */
  void consume(UUID reservationId);
}
