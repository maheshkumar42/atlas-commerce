package com.atlascommerce.fulfillment.internal.application;

import com.atlascommerce.fulfillment.ShipmentEvent;
import com.atlascommerce.fulfillment.internal.domain.Shipment;
import com.atlascommerce.fulfillment.internal.domain.ShipmentState;
import com.atlascommerce.platform.EventOutbox;
import org.apache.kafka.clients.admin.NewTopic;
import org.springframework.context.annotation.Bean;
import org.springframework.stereotype.Component;

/** Tells the rest of the world what happened to a shipment. */
@Component
class ShipmentEvents {

  private final EventOutbox outbox;

  ShipmentEvents(EventOutbox outbox) {
    this.outbox = outbox;
  }

  @Bean
  static NewTopic shipmentTopic() {
    return EventOutbox.topic(ShipmentEvent.TOPIC);
  }

  /** Publishes only what others need to know. */
  void publishChange(ShipmentState before, Shipment shipment) {
    if (shipment.getState() == before) {
      return;
    }
    var orderId = shipment.getOrderId();
    var id = shipment.getId();
    switch (shipment.getState()) {
      case PACKED -> outbox.publish(new ShipmentEvent.Packed(orderId, id));
      case SHIPPED -> outbox.publish(new ShipmentEvent.Shipped(orderId, id));
      case DELIVERED -> outbox.publish(new ShipmentEvent.Delivered(orderId, id));
      case DELIVERY_FAILED -> outbox.publish(new ShipmentEvent.DeliveryFailed(orderId, id));
      default -> {}
    }
  }
}
