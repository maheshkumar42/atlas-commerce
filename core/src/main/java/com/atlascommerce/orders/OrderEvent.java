package com.atlascommerce.orders;

import com.atlascommerce.platform.DomainEvent;
import com.atlascommerce.platform.Money;
import java.util.List;
import java.util.UUID;

/** What happens to orders. The order ID is the key. */
public sealed interface OrderEvent extends DomainEvent {

  String TOPIC = "atlas.orders";

  UUID orderId();

  @Override
  default String topic() {
    return TOPIC;
  }

  @Override
  default UUID key() {
    return orderId();
  }

  /** The customer placed the order. It is not paid yet. */
  record Placed(UUID orderId, UUID customerId, List<Line> lines, Money total)
      implements OrderEvent {

    public record Line(String sku, String name, int quantity, Money unitPrice) {}

    @Override
    public String type() {
      return "order.placed.v1";
    }
  }

  /** The stock is reserved, the money is held, and the order can be shipped. */
  record Confirmed(UUID orderId, UUID customerId) implements OrderEvent {

    @Override
    public String type() {
      return "order.confirmed.v1";
    }
  }

  /** There was not enough stock. */
  record Rejected(UUID orderId, UUID customerId, String reason) implements OrderEvent {

    @Override
    public String type() {
      return "order.rejected.v1";
    }
  }

  /**
   * The stock and the money were given back.
   *
   * @param reason may be shown to the customer
   */
  record Cancelled(UUID orderId, UUID customerId, String reason) implements OrderEvent {

    @Override
    public String type() {
      return "order.cancelled.v1";
    }
  }
}
