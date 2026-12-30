package com.atlascommerce.orders;

import static java.nio.charset.StandardCharsets.UTF_8;

import com.atlascommerce.cart.internal.application.CartService;
import com.atlascommerce.fulfillment.ShipmentEvent;
import com.atlascommerce.orders.internal.application.PlaceOrder;
import com.atlascommerce.orders.internal.domain.Address;
import com.atlascommerce.platform.EventConsumer;
import com.atlascommerce.platform.EventInbox;
import com.atlascommerce.platform.Money;
import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.boot.test.context.TestComponent;
import org.springframework.jdbc.core.simple.JdbcClient;

/** Prepares purchases, and passes on events as Kafka would. */
@TestComponent
public class TestShop {

  /** One customer with 2 units in the cart, and a product that nobody else buys. */
  public record Purchase(String sku, PlaceOrder request) {}

  private final JdbcClient jdbc;
  private final CartService carts;
  private final EventInbox inbox;
  private final EventConsumer orders;

  TestShop(JdbcClient jdbc, CartService carts, EventInbox inbox, List<EventConsumer> consumers) {
    this.jdbc = jdbc;
    this.carts = carts;
    this.inbox = inbox;
    this.orders =
        consumers.stream().filter(c -> c.name().equals("orders")).findFirst().orElseThrow();
  }

  public Purchase prepare(String paymentToken, int unitsInStock) {
    UUID customer = UUID.randomUUID();
    String sku = "SKU-" + UUID.randomUUID().toString().substring(0, 18).toUpperCase();
    addProduct(sku, unitsInStock);
    carts.setQuantity(customer, sku, 2);
    var address = new Address("Ana Diaz", "1 Main St", null, "Austin", "TX", "78701", "US");
    var total = Money.usd(new BigDecimal("49.19"));
    return new Purchase(
        sku, new PlaceOrder(customer, UUID.randomUUID(), address, paymentToken, total));
  }

  /** Passes the new events of the shipment to the orders module. */
  public void sendShipmentEvents(UUID orderId) {
    jdbc.sql(
            """
            SELECT id::text, type, payload FROM platform.outbox_event
            WHERE topic = 'atlas.shipments' AND key = ?
                AND id NOT IN (
                    SELECT event_id FROM platform.processed_event WHERE consumer = 'orders')
            ORDER BY position
            """)
        .param(orderId.toString())
        .query()
        .listOfRows()
        .forEach(event -> {
          var message =
              new ConsumerRecord<>(
                  ShipmentEvent.TOPIC, 0, 0, orderId.toString(), (String) event.get("payload"));
          message.headers().add("ce_id", bytes(event.get("id")));
          message.headers().add("ce_type", bytes(event.get("type")));
          message.headers().add("ce_time", bytes("2026-12-01T10:00:00Z"));
          inbox.receive(orders, message);
        });
  }

  private static byte[] bytes(Object text) {
    return text.toString().getBytes(UTF_8);
  }

  private void addProduct(String sku, int unitsInStock) {
    UUID id = UUID.randomUUID();
    jdbc.sql(
            """
            WITH category AS (
                INSERT INTO catalog.category VALUES (:id, :sku, 0, now(), now())),
            product AS (
                INSERT INTO catalog.product
                VALUES (:id, :sku, 'Shirt', '', 20, 'USD', :id, true, 0, now(), now())),
            warehouse AS (
                INSERT INTO inventory.warehouse
                VALUES (:id, left(:sku, 20), 'Warehouse', true, 0, now(), now()))
            INSERT INTO inventory.stock_item (sku, warehouse_id, on_hand)
            VALUES (:sku, :id, :units)
            """)
        .param("id", id)
        .param("sku", sku)
        .param("units", unitsInStock)
        .update();
  }
}
