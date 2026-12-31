package com.atlascommerce.fulfillment.internal.application;

import com.atlascommerce.fulfillment.internal.domain.Shipment;
import com.atlascommerce.fulfillment.internal.domain.ShipmentState;
import java.time.Instant;
import java.util.UUID;

/** A shipment in a list. The address is left out, because a list does not need it. */
public record ShipmentSummary(
    UUID id,
    UUID orderId,
    UUID warehouseId,
    ShipmentState state,
    UUID pickerId,
    Instant requestedAt) {

  static ShipmentSummary of(Shipment shipment) {
    return new ShipmentSummary(
        shipment.getId(),
        shipment.getOrderId(),
        shipment.getWarehouseId(),
        shipment.getState(),
        shipment.getPickerId(),
        shipment.getCreatedAt());
  }
}
