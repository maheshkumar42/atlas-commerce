package com.atlascommerce.orders.internal.application;

import com.atlascommerce.orders.internal.domain.Order;
import com.atlascommerce.orders.internal.persistence.OrderRepository;
import com.atlascommerce.platform.EventConsumer;
import com.atlascommerce.platform.EventInbox;
import com.atlascommerce.platform.ReceivedEvent;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/**
 * Moves an order when its shipment moves.
 *
 * <p>It only saves the new state. A job then takes the payment or corrects the stock, because that
 * can fail and must not stop the events of other orders.
 */
@Component
class ShipmentFollower implements EventConsumer {

  private static final String NAME = "orders";
  private static final String SHIPMENTS = "atlas.shipments";

  /** What we need from the events of the fulfillment service. "contracts" describes them. */
  private record Shipment(UUID orderId) {}

  private final EventInbox inbox;
  private final OrderRepository orders;
  private final JsonMapper json;

  ShipmentFollower(EventInbox inbox, OrderRepository orders, JsonMapper json) {
    this.inbox = inbox;
    this.orders = orders;
    this.json = json;
  }

  @KafkaListener(groupId = NAME, topics = SHIPMENTS)
  void receive(ConsumerRecord<String, String> message) {
    inbox.receive(this, message);
  }

  @Override
  public String name() {
    return NAME;
  }

  @Override
  public List<String> topics() {
    return List.of(SHIPMENTS);
  }

  @Override
  public void handle(ReceivedEvent event) {
    switch (event.type()) {
      case "shipment.packed.v1" -> change(event, Order::packed);
      case "shipment.shipped.v1" -> change(event, Order::shipped);
      case "shipment.delivered.v1" -> change(event, Order::delivered);
      case "shipment.delivery-failed.v1" -> change(event, Order::deliveryFailed);
      default -> {} // Orders do not need it.
    }
  }

  private void change(ReceivedEvent event, Consumer<Order> change) {
    var orderId = json.readValue(event.payload(), Shipment.class).orderId();
    change.accept(orders.findAndLock(orderId).orElseThrow(() -> OrderQueries.notFound(orderId)));
  }
}
