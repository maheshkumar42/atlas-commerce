package com.atlascommerce.notifications.internal.application;

import com.atlascommerce.notifications.internal.domain.Notification;
import com.atlascommerce.notifications.internal.domain.NotificationType;
import com.atlascommerce.notifications.internal.persistence.NotificationRepository;
import com.atlascommerce.platform.EventConsumer;
import com.atlascommerce.platform.EventInbox;
import com.atlascommerce.platform.Money;
import com.atlascommerce.platform.ReceivedEvent;
import java.time.Instant;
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

  /** The core used the same name before, so we continue exactly where it stopped. */
  private static final String NAME = "notifications";

  private static final String ORDERS = "atlas.orders";
  private static final String PAYMENTS = "atlas.payments";
  private static final String SHIPMENTS = "atlas.shipments";

  /**
   * The fields that we need from all events. Those that an event does not have are null.
   *
   * <p>We do not share classes with the core, so that both can be changed and deployed alone. The
   * folder "contracts" has an example of every event.
   */
  private record Content(UUID orderId, UUID customerId, String reason, Money amount) {}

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
      topics = {ORDERS, PAYMENTS, SHIPMENTS})
  void receive(ConsumerRecord<String, String> message) {
    inbox.receive(this, message);
  }

  @Override
  public String name() {
    return NAME;
  }

  @Override
  public List<String> topics() {
    return List.of(ORDERS, PAYMENTS, SHIPMENTS);
  }

  @Override
  public void handle(ReceivedEvent event) {
    var content = json.readValue(event.payload(), Content.class);
    switch (event.type()) {
      case "order.placed.v1" -> notifications.saveCustomer(content.orderId(), content.customerId());
      case "order.confirmed.v1" -> add(event, content, NotificationType.ORDER_CONFIRMED, null);
      case "order.rejected.v1" ->
          add(event, content, NotificationType.ORDER_REJECTED, content.reason());
      case "order.cancelled.v1" ->
          add(event, content, NotificationType.ORDER_CANCELLED, content.reason());
      case "payment.refunded.v1" ->
          add(event, content, NotificationType.PAYMENT_REFUNDED, format(content.amount()));
      case "shipment.shipped.v1" -> add(event, content, NotificationType.ORDER_SHIPPED, null);
      case "shipment.delivered.v1" -> add(event, content, NotificationType.ORDER_DELIVERED, null);
      case "shipment.delivery-failed.v1" ->
          add(event, content, NotificationType.DELIVERY_FAILED, null);
      default -> {} // Customers do not need to know.
    }
  }

  private void add(ReceivedEvent event, Content content, NotificationType type, String detail) {
    if (!Notification.isOldNews(event.time(), Instant.now())) {
      notifications.add(event.id(), content.orderId(), type, detail);
    }
  }

  private static String format(Money money) {
    return money.amount() + " " + money.currency();
  }
}
