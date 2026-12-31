package com.atlascommerce.orders.internal.application;

import com.atlascommerce.cart.CartView;
import com.atlascommerce.cart.ShoppingCarts;
import com.atlascommerce.fulfillment.DeliveryAddress;
import com.atlascommerce.fulfillment.ShipmentItem;
import com.atlascommerce.fulfillment.ShipmentRequest;
import com.atlascommerce.fulfillment.Shipments;
import com.atlascommerce.inventory.StockReservations;
import com.atlascommerce.orders.internal.domain.Address;
import com.atlascommerce.orders.internal.domain.Amounts;
import com.atlascommerce.orders.internal.domain.Order;
import com.atlascommerce.orders.internal.domain.OrderLine;
import com.atlascommerce.orders.internal.domain.OrderState;
import com.atlascommerce.orders.internal.persistence.OrderRepository;
import com.atlascommerce.payments.PaymentStatus;
import com.atlascommerce.payments.Payments;
import com.atlascommerce.platform.AuditLog;
import com.atlascommerce.platform.ConflictException;
import com.atlascommerce.platform.Constraints;
import com.atlascommerce.platform.Money;
import com.atlascommerce.platform.UnavailableException;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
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
@EnableConfigurationProperties(OrderSettings.class)
public class OrderProcess {

  private static final Logger log = LoggerFactory.getLogger(OrderProcess.class);

  private final OrderRepository orders;
  private final OrderQueries queries;
  private final ShoppingCarts carts;
  private final StockReservations stock;
  private final Payments payments;
  private final Shipments shipments;
  private final OrderEvents events;
  private final AuditLog audit;
  private final TransactionTemplate transaction;
  private final OrderSettings settings;
  private final ObservationRegistry observations;

  OrderProcess(
      OrderRepository orders,
      OrderQueries queries,
      ShoppingCarts carts,
      StockReservations stock,
      Payments payments,
      Shipments shipments,
      OrderEvents events,
      AuditLog audit,
      TransactionTemplate transaction,
      OrderSettings settings,
      ObservationRegistry observations) {
    this.orders = orders;
    this.queries = queries;
    this.carts = carts;
    this.stock = stock;
    this.payments = payments;
    this.shipments = shipments;
    this.events = events;
    this.audit = audit;
    this.transaction = transaction;
    this.settings = settings;
    this.observations = observations;
  }

  /** Orders the customer's cart. Repeating the request returns the same order. */
  public OrderView place(PlaceOrder request) {
    Order order = findPlaced(request).orElseGet(() -> create(request));
    if (order.getState().isUnfinished()) {
      tryToResume(order.getId());
    }
    return queries.get(order.getId());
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

  /** Continues an order now, for example because an outage is over. */
  public OrderView retry(UUID id) {
    transaction.executeWithoutResult(status -> {
      Order order = lock(id);
      order.retryCapture();
      audit.record("order.retried", id, "State " + order.getState());
    });
    tryToResume(id);
    return queries.get(id);
  }

  /**
   * For the job, which runs on several servers. The first one that locks the order plans its next
   * attempt, so the others see that it is no longer due, and take another one.
   */
  void resumeIfDue(UUID id) {
    boolean isOurs =
        transaction.execute(status -> {
          Order order = lock(id);
          if (!order.isDue(Instant.now())) {
            return false;
          }
          order.planNextAttempt(Instant.now());
          return true;
        });
    if (isOurs) {
      resume(id);
    }
  }

  /** Continues an unfinished order from its saved state, as far as possible. */
  void resume(UUID id) {
    // In a trace, this finds an order also when a job continues it much later.
    Observation.createNotStarted("order.continue", observations)
        .highCardinalityKeyValue("order.id", id.toString())
        .observe(() -> {
          try {
            continueFrom(planAttempt(id), id);
          } catch (RuntimeException e) {
            saveProblem(id, e);
            throw e;
          }
        });
  }

  private OrderState planAttempt(UUID id) {
    return change(
        id,
        order -> {
          order.planNextAttempt(Instant.now());
          order.cancelIfLate(settings.finishWithin(), Instant.now());
        });
  }

  /** The customer does not wait for the steps after the confirmation. A job does them. */
  private void continueFrom(OrderState state, UUID id) {
    OrderState previous;
    do {
      previous = state;
      state =
          switch (previous) {
            case CREATED -> reserveStock(id);
            case INVENTORY_RESERVED -> authorizePayment(id);
            case PAYMENT_AUTHORIZED -> confirm(id);
            case CONFIRMED -> requestShipment(id);
            case READY_TO_SHIP -> capturePayment(id);
            case SHIPPED, DELIVERED, DELIVERY_FAILED -> settle(id);
            case CANCELLING -> finishCancelling(id);
            case FULFILLMENT_PENDING, CANCELLED, REJECTED -> previous;
          };
    } while (state != previous && state.isUnfinished());
  }

  /** Saves only the type of the error, because its text can contain personal data. */
  private void saveProblem(UUID id, RuntimeException problem) {
    try {
      change(id, order -> order.attemptFailed(problem.getClass().getSimpleName()));
    } catch (RuntimeException e) {
      // For example, the database is down. The first error is more important.
      problem.addSuppressed(e);
    }
  }

  /** The order is saved, so an error now is not the customer's problem: a job tries again. */
  private void tryToResume(UUID id) {
    try {
      resume(id);
    } catch (UnavailableException e) {
      log.warn("Order {} has to wait: {}", id, e.getMessage());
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
      return transaction.execute(status -> {
        Order order = orders.saveAndFlush(newOrder(request, cart));
        events.publishPlaced(order);
        return order;
      });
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
        request.shippingAddress(),
        request.paymentToken());
  }

  private OrderState reserveStock(UUID id) {
    var reservation = stock.reserve(id, load(id).getQuantities());
    OrderState state =
        changeIf(
            OrderState.CREATED,
            id,
            current ->
                reservation.ifPresentOrElse(
                    held -> current.stockReserved(held.id(), held.expiresAt()),
                    () -> current.reject("We do not have every item in stock.")));
    if (isCancelled(state)) {
      reservation.ifPresent(held -> stock.release(held.id()));
    }
    return state;
  }

  /** An unknown result changes nothing. The order waits, and a job asks again. */
  private OrderState authorizePayment(UUID id) {
    Order order = load(id);
    if (order.getState() != OrderState.INVENTORY_RESERVED) {
      return order.getState();
    }
    // If the order is cancelled now, the cancellation also finds and cancels this payment.
    var payment = payments.authorize(id, order.getTotal(), order.getPaymentToken());
    return changeIf(
        OrderState.INVENTORY_RESERVED,
        id,
        current -> {
          switch (payment) {
            case AUTHORIZED -> current.paymentAuthorized();
            case DECLINED -> current.startCancelling("The payment was declined.");
            case CANCELLED -> current.startCancelling("The payment was cancelled.");
            case UNKNOWN -> waitForProvider(current);
          }
        });
  }

  /** The stock is reserved again if the payment took too long. */
  private OrderState confirm(UUID id) {
    Order order = load(id);
    var reservation = stock.reserve(id, order.getQuantities());
    // Saved before it is confirmed, so that a cancellation always finds the stock to release.
    OrderState state =
        changeIf(
            OrderState.PAYMENT_AUTHORIZED,
            id,
            current ->
                reservation.ifPresentOrElse(
                    held -> current.replaceReservation(held.id()),
                    () ->
                        current.startCancelling("An item sold out before the payment finished.")));
    if (isCancelled(state)) {
      reservation.ifPresent(held -> stock.release(held.id()));
    }
    if (state != OrderState.PAYMENT_AUTHORIZED || !stock.confirm(reservation.orElseThrow().id())) {
      return state;
    }
    // Not earlier, because a customer whose card is declined wants to try again with the same cart.
    carts.clearIfUnchanged(order.getCustomerId(), order.getCartRevision());
    return changeIf(OrderState.PAYMENT_AUTHORIZED, id, Order::confirm);
  }

  private OrderState requestShipment(UUID id) {
    Order order = load(id);
    if (order.getState() != OrderState.CONFIRMED) {
      return order.getState();
    }
    // If the order is cancelled now, the cancellation also stops this shipment.
    shipments.request(
        new ShipmentRequest(
            id,
            stock.get(order.getReservationId()).warehouseId(),
            order.getLines().stream()
                .map(line -> new ShipmentItem(line.sku(), line.name(), line.quantity()))
                .toList(),
            deliveryAddress(order.getShippingAddress())));
    return changeIf(OrderState.CONFIRMED, id, Order::shipmentRequested);
  }

  private static DeliveryAddress deliveryAddress(Address address) {
    return new DeliveryAddress(
        address.recipient(),
        address.line1(),
        address.line2(),
        address.city(),
        address.region(),
        address.postalCode(),
        address.country());
  }

  /** The parcel may leave only when we have the money. */
  private OrderState capturePayment(UUID id) {
    Order order = load(id);
    UUID attempt = order.getCaptureAttempt();
    if (order.getState() != OrderState.READY_TO_SHIP || attempt == null) {
      return order.getState();
    }
    var payment = payments.capture(id, attempt);
    if (payment == PaymentStatus.CAPTURED) {
      shipments.release(id);
    }
    return changeIf(
        OrderState.READY_TO_SHIP,
        id,
        current -> {
          switch (payment) {
            case CAPTURED -> current.captured();
            case DECLINED -> current.captureRefused(attempt);
            case UNKNOWN -> waitForProvider(current);
            case AUTHORIZED, CANCELLED ->
                throw new IllegalStateException("The payment of order " + id + " is " + payment);
          }
        });
  }

  /** Corrects the stock after the parcel has left, and returns the money if it never arrived. */
  private OrderState settle(UUID id) {
    Order order = load(id);
    stock.consume(order.getReservationId());
    if (order.getState() == OrderState.DELIVERY_FAILED) {
      payments.refundRest(id, "The delivery failed.");
    }
    return changeIf(order.getState(), id, Order::settled);
  }

  /** The payment goes last, because the rest works even if the payment provider is down. */
  private OrderState finishCancelling(UUID id) {
    Order order = load(id);
    if (order.wasConfirmed()) {
      shipments.cancel(id);
    }
    // Without a reservation, the order never got as far as the payment.
    if (order.getReservationId() != null) {
      stock.release(order.getReservationId());
      if (!payments.cancel(id, order.getTotal())) {
        return changeIf(OrderState.CANCELLING, id, OrderProcess::waitForProvider);
      }
    }
    return changeIf(OrderState.CANCELLING, id, Order::finishCancelling);
  }

  private static void waitForProvider(Order order) {
    log.warn("The payment provider did not answer for order {}", order.getId());
    order.attemptFailed("The payment provider did not answer.");
  }

  private static boolean isCancelled(OrderState state) {
    return state == OrderState.CANCELLING || state == OrderState.CANCELLED;
  }

  /** Loads the order with its lines and history, for use outside a transaction. */
  private Order load(UUID id) {
    return transaction.execute(status -> {
      Order order = lock(id);
      order.getLines();
      order.getHistory();
      return order;
    });
  }

  private OrderState change(UUID id, Consumer<Order> change) {
    return transaction.execute(status -> {
      Order order = lock(id);
      OrderState before = order.getState();
      change.accept(order);
      events.publishChange(before, order);
      return order.getState();
    });
  }

  /** Does nothing if another request or job changed the state in the meantime. */
  private OrderState changeIf(OrderState expected, UUID id, Consumer<Order> change) {
    return change(
        id,
        order -> {
          if (order.getState() == expected) {
            change.accept(order);
          }
        });
  }

  /** Must be called in a transaction. */
  private Order lock(UUID id) {
    return orders.findAndLock(id).orElseThrow(() -> OrderQueries.notFound(id));
  }
}
