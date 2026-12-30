package com.atlascommerce.orders.internal.application;

import com.atlascommerce.orders.internal.domain.Address;
import com.atlascommerce.orders.internal.domain.Order;
import com.atlascommerce.orders.internal.domain.OrderState;
import com.atlascommerce.orders.internal.domain.StateChange;
import com.atlascommerce.platform.Money;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * An order as it was placed, with its current state.
 *
 * @param reservedUntil how long the stock is held while the payment has no result, or null
 */
public record OrderView(
    UUID id,
    UUID customerId,
    OrderState state,
    List<Item> items,
    String promotionCode,
    Totals totals,
    Address shippingAddress,
    Instant reservedUntil,
    Instant placedAt,
    List<StateChange> history) {

  public record Item(String sku, String name, Money unitPrice, int quantity, Money lineTotal) {}

  public record Totals(Money subtotal, Money discount, Money tax, Money shipping, Money total) {}

  static OrderView of(Order order) {
    var amounts = order.getAmounts();
    return new OrderView(
        order.getId(),
        order.getCustomerId(),
        order.getState(),
        order.getLines().stream()
            .map(line ->
                new Item(
                    line.sku(),
                    line.name(),
                    Money.usd(line.unitPrice()),
                    line.quantity(),
                    line.lineTotal()))
            .toList(),
        order.getPromotionCode(),
        new Totals(
            Money.usd(amounts.subtotal()),
            Money.usd(amounts.discount()),
            Money.usd(amounts.tax()),
            Money.usd(amounts.shipping()),
            Money.usd(amounts.total())),
        order.getShippingAddress(),
        order.getState() == OrderState.INVENTORY_RESERVED ? order.getReservedUntil() : null,
        order.getCreatedAt(),
        order.getHistory());
  }
}
