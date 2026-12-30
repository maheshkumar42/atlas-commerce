package com.atlascommerce.fulfillment.internal.application;

import com.atlascommerce.fulfillment.DeliveryAddress;
import com.atlascommerce.fulfillment.ShipmentItem;
import com.atlascommerce.fulfillment.internal.domain.Shipment;
import com.atlascommerce.fulfillment.internal.domain.ShipmentState;
import com.atlascommerce.fulfillment.internal.domain.ShipmentUpdate;
import java.util.List;
import java.util.UUID;

/** Everything the warehouse needs to pack and send a parcel. */
public record ShipmentView(
    UUID id,
    UUID orderId,
    UUID warehouseId,
    ShipmentState state,
    List<ShipmentItem> items,
    DeliveryAddress address,
    UUID pickerId,
    String carrier,
    String trackingNumber,
    List<ShipmentUpdate> updates) {

  static ShipmentView of(Shipment shipment) {
    return new ShipmentView(
        shipment.getId(),
        shipment.getOrderId(),
        shipment.getWarehouseId(),
        shipment.getState(),
        shipment.getItems(),
        shipment.getAddress(),
        shipment.getPickerId(),
        shipment.getCarrier(),
        shipment.getTrackingNumber(),
        shipment.getUpdates());
  }
}
