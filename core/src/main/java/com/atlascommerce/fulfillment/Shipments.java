package com.atlascommerce.fulfillment;

import java.util.Optional;
import java.util.UUID;

/**
 * Sends orders to customers. Every method is safe to repeat, and must be called outside a database
 * transaction, because it calls the fulfillment service.
 *
 * <p>Progress arrives as events, because the work takes hours or days.
 */
public interface Shipments {

  /** Asks the warehouse to pack an order. Does nothing if the order was already cancelled here. */
  void request(ShipmentRequest request);

  /** Allows a packed shipment to leave, because it is paid. */
  void release(UUID orderId);

  /**
   * Makes sure that nothing is sent, now or later. It fails after {@link #release}, because then
   * the parcel may already be on its way.
   */
  void cancel(UUID orderId);

  /** Returns nothing if no shipment was requested yet. */
  Optional<ShipmentTracking> find(UUID orderId);
}
