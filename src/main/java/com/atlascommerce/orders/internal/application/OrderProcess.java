package com.atlascommerce.orders.internal.application;

import com.atlascommerce.cart.CartView;
import com.atlascommerce.cart.ShoppingCarts;
import com.atlascommerce.inventory.StockReservations;
import com.atlascommerce.orders.internal.domain.Amounts;
import com.atlascommerce.orders.internal.domain.Order;
import com.atlascommerce.orders.internal.domain.OrderLine;
import com.atlascommerce.orders.internal.domain.OrderState;
import com.atlascommerce.orders.internal.persistence.OrderRepository;
import com.atlascommerce.platform.AuditLog;
import com.atlascommerce.platform.ConflictException;
import com.atlascommerce.platform.Constraints;
import com.atlascommerce.platform.Money;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Moves orders forward, one saved step at a time.
 *
 * <p>Other modules are called outside a transaction, and every step is safe to repeat. After a
 * crash, {@link #resume} continues from the saved state.
 */
@Service
public class OrderProcess {

  private static final Logger log = LoggerFactory.getLogger(OrderProcess.class);

  private static final Set<OrderState> NEEDS_NO_STOCK =
      Set.of(OrderState.REJECTED, OrderState.CANCELLING, OrderState.CANCELLED);

  private final OrderRepository orders;
  private final OrderQueries queries;
  private final ShoppingCarts carts;
  private final StockReservations stock;
  private final AuditLog audit;
  private final TransactionTemplate transaction;

  OrderProcess(
      OrderRepository orders,
      OrderQueries queries,
      ShoppingCarts carts,
      StockReservations stock,
      AuditLog audit,
      TransactionTemplate transaction) {
    this.orders = orders;
    this.queries = queries;
    this.carts = carts;
    this.stock = stock;
    this.audit = audit;
    this.transaction = transaction;
  }

  /** Orders the customer's cart. Repeating the request returns the same order. */
  public OrderView place(PlaceOrder request) {
    UUID id = findPlaced(request).orElseGet(() -> create(request)).getId();
    tryToResume(id);
    return queries.get(id);
  }

  public OrderView cancelOwn(UUID customerId, UUID id) {
    queries.getOwn(customerId, id);
    transaction.executeWithoutResult(
        status -> lock(id).startCancelling("Cancelled by the customer."));
    tryToResume(id);
    return queries.get(id);
  }

  /** The customer sees only that we cancelled it. The reason is for the audit log. */
  public OrderView cancelForCustomer(UUID id, String reason) {
    transaction.executeWithoutResult(status -> {
      if (lock(id).startCancelling("Cancelled by our team.")) {
        audit.record("order.cancelled", id, reason);
      }
    });
    tryToResume(id);
    return queries.get(id);
  }

  /** Continues an unfinished order from its saved state. Does nothing if it is not unfinished. */
  void resume(UUID id) {
    OrderState state =
        transaction.execute(status -> {
          Order order = lock(id);
          if (order.isUnpaidTooLong(Instant.now())) {
            order.startCancelling("The payment was not completed in time.");
          }
          return order.getState();
        });
    switch (state) {
      case CREATED -> reserveStock(id);
      case CANCELLING -> finishCancelling(id);
      default -> {
        // Nothing to do yet. Payment comes next.
      }
    }
  }

  /** The order is saved, so an error now is not the customer's problem: a job tries again. */
  private void tryToResume(UUID id) {
    try {
      resume(id);
    } catch (RuntimeException e) {
      log.error("Could not finish order {}. It will be tried again.", id, e);
    }
  }

  private Optional<Order> findPlaced(PlaceOrder request) {
    var placed =
        orders.findByCustomerIdAndIdempotencyKey(request.customerId(), request.idempotencyKey());
    placed
        .filter(order -> !order.matches(request.shippingAddress(), request.expectedTotal()))
        .ifPresent(order -> {
          throw new ConflictException("This idempotency key was used for a different order.");
        });
    return placed;
  }

  private Order create(PlaceOrder request) {
    try {
      CartView cart = carts.get(request.customerId());
      requireOrderable(cart, request.expectedTotal());
      return orders.saveAndFlush(newOrder(request, cart));
    } catch (ConflictException | DataIntegrityViolationException e) {
      // The same request may have succeeded a moment ago, and emptied the cart.
      return findPlaced(request).orElseThrow(() -> explain(e));
    }
  }

  private static void requireOrderable(CartView cart, Money expectedTotal) {
    if (cart.items().isEmpty()) {
      throw new ConflictException("Your cart is empty.");
    }
    if (!cart.canBeOrdered()) {
      throw new ConflictException("Your cart has a product we no longer sell. Remove it first.");
    }
    Money total = cart.totals().total();
    if (!total.equals(expectedTotal)) {
      throw new ConflictException(
          "The total has changed. Please check your cart again.", Map.of("currentTotal", total));
    }
  }

  private static RuntimeException explain(RuntimeException e) {
    return e instanceof DataIntegrityViolationException violation
            && Constraints.isViolated("uk_order_cart", violation)
        ? new ConflictException("This cart was already ordered.")
        : e;
  }

  private static Order newOrder(PlaceOrder request, CartView cart) {
    var totals = cart.totals();
    return new Order(
        request.customerId(),
        request.idempotencyKey(),
        cart.revision(),
        cart.items().stream()
            .map(item ->
                new OrderLine(item.sku(), item.name(), item.unitPrice().amount(), item.quantity()))
            .toList(),
        new Amounts(
            totals.subtotal().amount(),
            totals.discount().amount(),
            totals.tax().amount(),
            totals.shipping().amount(),
            totals.total().amount()),
        cart.promotionProblem() == null ? cart.promotionCode() : null,
        request.shippingAddress());
  }

  private void reserveStock(UUID id) {
    record Needed(UUID customerId, UUID cartRevision, Map<String, Integer> quantities) {}
    Needed needed =
        transaction.execute(status -> {
          Order order = lock(id);
          return new Needed(order.getCustomerId(), order.getCartRevision(), order.getQuantities());
        });

    var reservation = stock.reserve(id, needed.quantities());
    if (reservation.isPresent()) {
      // Before the next state is saved, so that a crash in between repeats it.
      carts.clearIfUnchanged(needed.customerId(), needed.cartRevision());
    }

    OrderState state =
        transaction.execute(status -> {
          Order order = lock(id);
          // The order may have been cancelled, or finished by another thread, in the meantime.
          if (order.getState() == OrderState.CREATED) {
            reservation.ifPresentOrElse(
                held -> order.stockReserved(held.id(), held.expiresAt()),
                () -> order.reject("We do not have every item in stock."));
          }
          return order.getState();
        });
    if (NEEDS_NO_STOCK.contains(state)) {
      reservation.ifPresent(held -> stock.release(held.id()));
    }
  }

  private void finishCancelling(UUID id) {
    UUID reservationId = transaction.execute(status -> lock(id).getReservationId());
    if (reservationId != null) {
      stock.release(reservationId);
    }
    transaction.executeWithoutResult(status -> {
      Order order = lock(id);
      if (order.getState() == OrderState.CANCELLING) {
        order.finishCancelling();
      }
    });
  }

  /** Must be called in a transaction. */
  private Order lock(UUID id) {
    return orders.findAndLock(id).orElseThrow(() -> OrderQueries.notFound(id));
  }
}
