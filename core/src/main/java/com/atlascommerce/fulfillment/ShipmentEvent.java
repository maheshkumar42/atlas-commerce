package com.atlascommerce.fulfillment;

import com.atlascommerce.platform.DomainEvent;
import java.util.UUID;

/** What happens to the shipment of an order. The order ID is the key. */
public sealed interface ShipmentEvent extends DomainEvent {

  String TOPIC = "atlas.shipments";

  UUID orderId();

  @Override
  default String topic() {
    return TOPIC;
  }

  @Override
  default UUID key() {
    return orderId();
  }

  /** The parcel is packed. It must be paid before it can leave. */
  record Packed(UUID orderId, UUID shipmentId) implements ShipmentEvent {

    @Override
    public String type() {
      return "shipment.packed.v1";
    }
  }

  /** The carrier has the parcel. */
  record Shipped(UUID orderId, UUID shipmentId) implements ShipmentEvent {

    @Override
    public String type() {
      return "shipment.shipped.v1";
    }
  }

  /** The customer has the parcel. */
  record Delivered(UUID orderId, UUID shipmentId) implements ShipmentEvent {

    @Override
    public String type() {
      return "shipment.delivered.v1";
    }
  }

  /** The carrier has given up. */
  record DeliveryFailed(UUID orderId, UUID shipmentId) implements ShipmentEvent {

    @Override
    public String type() {
      return "shipment.delivery-failed.v1";
    }
  }
}
