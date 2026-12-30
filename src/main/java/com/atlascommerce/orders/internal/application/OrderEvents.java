package com.atlascommerce.orders.internal.application;

import com.atlascommerce.orders.OrderEvent;
import com.atlascommerce.orders.internal.domain.Order;
import com.atlascommerce.orders.internal.domain.OrderState;
import com.atlascommerce.platform.EventOutbox;
import com.atlascommerce.platform.Money;
import org.apache.kafka.clients.admin.NewTopic;
import org.springframework.context.annotation.Bean;
import org.springframework.kafka.config.TopicBuilder;
import org.springframework.stereotype.Component;

/** Tells the rest of the world what happened to an order. */
@Component
class OrderEvents {

  private final EventOutbox outbox;

  OrderEvents(EventOutbox outbox) {
    this.outbox = outbox;
  }

  @Bean
  static NewTopic orderTopic() {
    return TopicBuilder.name(OrderEvent.TOPIC).partitions(3).build();
  }

  void publishPlaced(Order order) {
    var lines =
        order.getLines().stream()
            .map(line ->
                new OrderEvent.Placed.Line(
                    line.sku(), line.name(), line.quantity(), Money.usd(line.unitPrice())))
            .toList();
    outbox.publish(
        new OrderEvent.Placed(order.getId(), order.getCustomerId(), lines, order.getTotal()));
  }

  /** Publishes nothing for the steps in between, because only this module cares about them. */
  void publishChange(OrderState before, Order order) {
    if (order.getState() == before) {
      return;
    }
    var id = order.getId();
    var customerId = order.getCustomerId();
    switch (order.getState()) {
      case CONFIRMED -> outbox.publish(new OrderEvent.Confirmed(id, customerId));
      case REJECTED ->
          outbox.publish(new OrderEvent.Rejected(id, customerId, order.getLastReason()));
      case CANCELLED ->
          outbox.publish(new OrderEvent.Cancelled(id, customerId, order.getLastReason()));
      default -> {}
    }
  }
}
