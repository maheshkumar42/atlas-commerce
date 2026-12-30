package com.atlascommerce.orders.internal.application;

import com.atlascommerce.orders.internal.domain.Order;
import com.atlascommerce.orders.internal.domain.OrderState;
import java.time.Instant;
import java.util.UUID;

/**
 * An order whose last attempt to continue failed.
 *
 * @param problem why it failed. The log has the details.
 * @param nextAttemptAt when we try again without help, or null if a manager must decide
 */
public record StuckOrder(
    UUID id, OrderState state, String problem, Instant placedAt, Instant nextAttemptAt) {

  static StuckOrder of(Order order) {
    return new StuckOrder(
        order.getId(),
        order.getState(),
        order.getLastProblem(),
        order.getCreatedAt(),
        order.getNextAttemptAt());
  }
}
