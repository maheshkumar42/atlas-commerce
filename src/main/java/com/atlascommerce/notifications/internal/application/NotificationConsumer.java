package com.atlascommerce.notifications.internal.application;

import com.atlascommerce.fulfillment.ShipmentEvent;
import com.atlascommerce.notifications.internal.domain.NotificationType;
import com.atlascommerce.notifications.internal.persistence.NotificationRepository;
import com.atlascommerce.orders.OrderEvent;
import com.atlascommerce.payments.PaymentEvent;
import com.atlascommerce.platform.EventConsumer;
import com.atlascommerce.platform.EventInbox;
import com.atlascommerce.platform.Money;
import com.atlascommerce.platform.ReceivedEvent;
import java.util.List;
import java.util.UUID;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/**
 * Saves an email for every event that customers want to know about.
 *
 * <p>It does not send them. A slow mail server must not stop the events, and an event that arrives
 * twice must not cause two emails.
 */
@Component
class NotificationConsumer implements EventConsumer {

  private static final String NAME = "notifications";

  private final EventInbox inbox;
  private final NotificationRepository notifications;
  private final JsonMapper json;

  NotificationConsumer(EventInbox inbox, NotificationRepository notifications, JsonMapper json) {
    this.inbox = inbox;
    this.notifications = notifications;
    this.json = json;
  }

  @KafkaListener(
      groupId = NAME,
      topics = {OrderEvent.TOPIC, PaymentEvent.TOPIC, ShipmentEvent.TOPIC})
  void receive(ConsumerRecord<String, String> message) {
    inbox.receive(this, message);
  }

  @Override
  public String name() {
    return NAME;
  }

  @Override
  public List<String> topics() {
    return List.of(OrderEvent.TOPIC, PaymentEvent.TOPIC, ShipmentEvent.TOPIC);
  }

  @Override
  public void handle(ReceivedEvent event) {
    switch (event.type()) {
      case "order.placed.v1" -> {
        var order = read(event, OrderEvent.Placed.class);
        notifications.saveCustomer(order.orderId(), order.customerId());
      }
      case "order.confirmed.v1" ->
          add(
              event,
              read(event, OrderEvent.Confirmed.class).orderId(),
              NotificationType.ORDER_CONFIRMED,
              null);
      case "order.rejected.v1" -> {
        var order = read(event, OrderEvent.Rejected.class);
        add(event, order.orderId(), NotificationType.ORDER_REJECTED, order.reason());
      }
      case "order.cancelled.v1" -> {
        var order = read(event, OrderEvent.Cancelled.class);
        add(event, order.orderId(), NotificationType.ORDER_CANCELLED, order.reason());
      }
      case "payment.refunded.v1" -> {
        var refund = read(event, PaymentEvent.Refunded.class);
        add(event, refund.orderId(), NotificationType.PAYMENT_REFUNDED, format(refund.amount()));
      }
      case "shipment.shipped.v1" ->
          add(
              event,
              read(event, ShipmentEvent.Shipped.class).orderId(),
              NotificationType.ORDER_SHIPPED,
              null);
      case "shipment.delivered.v1" ->
          add(
              event,
              read(event, ShipmentEvent.Delivered.class).orderId(),
              NotificationType.ORDER_DELIVERED,
              null);
      case "shipment.delivery-failed.v1" ->
          add(
              event,
              read(event, ShipmentEvent.DeliveryFailed.class).orderId(),
              NotificationType.DELIVERY_FAILED,
              null);
      default -> {} // Customers do not need to know.
    }
  }

  private void add(ReceivedEvent event, UUID orderId, NotificationType type, String detail) {
    if (!event.time().isBefore(notifications.sendingSince())) {
      notifications.add(event.id(), orderId, type, detail);
    }
  }

  private static String format(Money money) {
    return money.amount() + " " + money.currency();
  }

  private <T> T read(ReceivedEvent event, Class<T> type) {
    return json.readValue(event.payload(), type);
  }
}
