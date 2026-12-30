package com.atlascommerce.reporting.internal.application;

import com.atlascommerce.fulfillment.ShipmentEvent;
import com.atlascommerce.orders.OrderEvent;
import com.atlascommerce.platform.EventInbox;
import com.atlascommerce.platform.Money;
import com.atlascommerce.platform.ReadModel;
import com.atlascommerce.platform.ReceivedEvent;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/**
 * Collects what the sales reports need, so that they never slow down the tables of orders.
 *
 * <p>Orders and payments use different topics, so the capture can arrive before the order. Every
 * change must work in any order.
 */
@Component
class SalesReadModel implements ReadModel {

  private static final String NAME = "reporting";
  private static final String PAYMENTS = "atlas.payments";

  /**
   * What we need from the events of the payment service. The folder "contracts" describes them.
   *
   * @param amount what was taken, or what was returned with this refund
   */
  private record Payment(UUID orderId, Money amount) {}

  private final EventInbox inbox;
  private final JdbcClient jdbc;
  private final JsonMapper json;

  SalesReadModel(EventInbox inbox, JdbcClient jdbc, JsonMapper json) {
    this.inbox = inbox;
    this.jdbc = jdbc;
    this.json = json;
  }

  @KafkaListener(
      groupId = NAME,
      topics = {OrderEvent.TOPIC, PAYMENTS, ShipmentEvent.TOPIC})
  void receive(ConsumerRecord<String, String> message) {
    inbox.receive(this, message);
  }

  @Override
  public String name() {
    return NAME;
  }

  @Override
  public List<String> topics() {
    return List.of(OrderEvent.TOPIC, PAYMENTS, ShipmentEvent.TOPIC);
  }

  @Override
  public void handle(ReceivedEvent event) {
    switch (event.type()) {
      case "order.placed.v1" -> placed(read(event, OrderEvent.Placed.class), event.time());
      case "order.confirmed.v1" -> confirmed(read(event, OrderEvent.Confirmed.class), event.time());
      case "order.rejected.v1" ->
          ended(read(event, OrderEvent.Rejected.class).orderId(), "REJECTED");
      case "order.cancelled.v1" ->
          ended(read(event, OrderEvent.Cancelled.class).orderId(), "CANCELLED");
      case "payment.authorized.v1" -> countPayment(event.time(), "authorized");
      case "payment.declined.v1" -> countPayment(event.time(), "declined");
      case "payment.capture-failed.v1" -> countPayment(event.time(), "capture_refused");
      case "payment.captured.v1" -> captured(read(event, Payment.class));
      case "payment.refunded.v1" -> refunded(read(event, Payment.class));
      case "shipment.shipped.v1" ->
          reached(read(event, ShipmentEvent.Shipped.class).orderId(), "shipped_at", event.time());
      case "shipment.delivered.v1" ->
          reached(
              read(event, ShipmentEvent.Delivered.class).orderId(), "delivered_at", event.time());
      case "shipment.delivery-failed.v1" ->
          reached(
              read(event, ShipmentEvent.DeliveryFailed.class).orderId(),
              "delivery_failed_at",
              event.time());
      default -> {} // The reports do not need it.
    }
  }

  @Override
  public void clear() {
    jdbc.sql("DELETE FROM reporting.sale_line").update();
    jdbc.sql("DELETE FROM reporting.sale").update();
    jdbc.sql("DELETE FROM reporting.payment_day").update();
  }

  private <T> T read(ReceivedEvent event, Class<T> type) {
    return json.readValue(event.payload(), type);
  }

  private void placed(OrderEvent.Placed order, Instant time) {
    jdbc.sql(
            """
            INSERT INTO reporting.sale AS sale (order_id, placed_at, state, total)
            VALUES (:orderId, :placedAt, 'PLACED', :total)
            ON CONFLICT (order_id) DO UPDATE
                SET placed_at = excluded.placed_at,
                    state = coalesce(sale.state, excluded.state),
                    total = excluded.total
            """)
        .param("orderId", order.orderId())
        .param("placedAt", time.atOffset(ZoneOffset.UTC))
        .param("total", order.total().amount())
        .update();
    int position = 0;
    for (var line : order.lines()) {
      jdbc.sql(
              """
              INSERT INTO reporting.sale_line (order_id, position, sku, name, quantity, unit_price)
              VALUES (:orderId, :position, :sku, :name, :quantity, :unitPrice)
              """)
          .param("orderId", order.orderId())
          .param("position", position++)
          .param("sku", line.sku())
          .param("name", line.name())
          .param("quantity", line.quantity())
          .param("unitPrice", line.unitPrice().amount())
          .update();
    }
  }

  /** Ignored if we already know how the order ended, because this is the older event. */
  private void confirmed(OrderEvent.Confirmed order, Instant time) {
    reached(order.orderId(), "confirmed_at", time);
    jdbc.sql(
            """
            INSERT INTO reporting.sale AS sale (order_id, state) VALUES (:orderId, 'CONFIRMED')
            ON CONFLICT (order_id) DO UPDATE SET state = excluded.state
                WHERE sale.state IS NULL OR sale.state = 'PLACED'
            """)
        .param("orderId", order.orderId())
        .update();
  }

  /** Saves when the order reached a step. The column is one of our own names, never user input. */
  private void reached(UUID orderId, String column, Instant time) {
    jdbc.sql(
            """
            INSERT INTO reporting.sale (order_id, %1$s) VALUES (:orderId, :time)
            ON CONFLICT (order_id) DO UPDATE SET %1$s = excluded.%1$s
            """
                .formatted(column))
        .param("orderId", orderId)
        .param("time", time.atOffset(ZoneOffset.UTC))
        .update();
  }

  private void countPayment(Instant time, String column) {
    jdbc.sql(
            """
            INSERT INTO reporting.payment_day AS total (day, %1$s) VALUES (:day, 1)
            ON CONFLICT (day) DO UPDATE SET %1$s = total.%1$s + 1
            """
                .formatted(column))
        .param("day", LocalDate.ofInstant(time, ZoneOffset.UTC))
        .update();
  }

  private void ended(UUID orderId, String state) {
    jdbc.sql(
            """
            INSERT INTO reporting.sale (order_id, state) VALUES (:orderId, :state)
            ON CONFLICT (order_id) DO UPDATE SET state = excluded.state
            """)
        .param("orderId", orderId)
        .param("state", state)
        .update();
  }

  private void captured(Payment payment) {
    jdbc.sql(
            """
            INSERT INTO reporting.sale (order_id, captured) VALUES (:orderId, :amount)
            ON CONFLICT (order_id) DO UPDATE SET captured = excluded.captured
            """)
        .param("orderId", payment.orderId())
        .param("amount", payment.amount().amount())
        .update();
  }

  /** Adds the amount, because a payment can have several refunds. */
  private void refunded(Payment refund) {
    jdbc.sql(
            """
            INSERT INTO reporting.sale AS sale (order_id, refunded) VALUES (:orderId, :amount)
            ON CONFLICT (order_id) DO UPDATE SET refunded = sale.refunded + excluded.refunded
            """)
        .param("orderId", refund.orderId())
        .param("amount", refund.amount().amount())
        .update();
  }
}
