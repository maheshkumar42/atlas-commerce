package com.atlascommerce.fulfillment;

import java.time.Instant;
import java.util.List;

/**
 * Where a parcel is, for the customer.
 *
 * @param carrier null until the parcel leaves
 * @param trackingNumber null until the parcel leaves
 */
public record ShipmentTracking(
    String state, String carrier, String trackingNumber, List<Update> updates) {

  /**
   * @param note may be null
   */
  public record Update(String state, String note, Instant happenedAt) {}
}
