package com.atlascommerce.orders.internal.application;

import com.atlascommerce.orders.internal.domain.Order;
import com.atlascommerce.orders.internal.domain.OrderState;
import com.atlascommerce.platform.Money;
import java.time.Instant;
import java.util.UUID;

/** An order in a list. */
public record OrderSummary(UUID id, OrderState state, Money total, Instant placedAt) {

  static OrderSummary of(Order order) {
    return new OrderSummary(
        order.getId(), order.getState(), order.getTotal(), order.getCreatedAt());
  }
}
