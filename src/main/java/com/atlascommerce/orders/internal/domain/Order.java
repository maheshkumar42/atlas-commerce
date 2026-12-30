package com.atlascommerce.orders.internal.domain;

import com.atlascommerce.platform.Backoff;
import com.atlascommerce.platform.BaseEntity;
import com.atlascommerce.platform.ConflictException;
import com.atlascommerce.platform.Money;
import jakarta.persistence.CollectionTable;
import jakarta.persistence.Column;
import jakarta.persistence.ElementCollection;
import jakarta.persistence.Embedded;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.OrderColumn;
import jakarta.persistence.Table;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * An order with everything the customer agreed to. Only its state changes after it was placed.
 *
 * <p>The entity has another name because "order" is a reserved word in queries.
 */
@Entity(name = "CustomerOrder")
@Table(schema = "orders", name = "customer_order")
public class Order extends BaseEntity {

  @Column(nullable = false, updatable = false)
  private UUID customerId;

  @Column(nullable = false, updatable = false)
  private UUID idempotencyKey;

  /** The version of the cart that was ordered, so the same cart is not ordered twice. */
  @Column(nullable = false, updatable = false)
  private UUID cartRevision;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false, length = 20)
  private OrderState state;

  @ElementCollection
  @CollectionTable(
      schema = "orders",
      name = "order_line",
      joinColumns = @JoinColumn(name = "order_id"))
  @OrderColumn(name = "position")
  private List<OrderLine> lines = new ArrayList<>();

  @Embedded private Amounts amounts;

  @Column(updatable = false, length = 30)
  private String promotionCode;

  @Embedded private Address shippingAddress;

  /** Kept only until the payment has a result. */
  @Column(length = 100)
  private String paymentToken;

  private UUID reservationId;

  private Instant reservedUntil;

  /** When a job continues this order, if it is still unfinished then. */
  @Column(nullable = false)
  private Instant nextAttemptAt;

  /** Why the last attempt failed, or null. */
  @Column(length = 200)
  private String lastProblem;

  @ElementCollection
  @CollectionTable(
      schema = "orders",
      name = "order_state_change",
      joinColumns = @JoinColumn(name = "order_id"))
  @OrderColumn(name = "position")
  private List<StateChange> history = new ArrayList<>();

  /** Required by JPA. */
  protected Order() {}

  public Order(
      UUID customerId,
      UUID idempotencyKey,
      UUID cartRevision,
      List<OrderLine> lines,
      Amounts amounts,
      String promotionCode,
      Address shippingAddress,
      String paymentToken) {
    if (lines.isEmpty()) {
      throw new IllegalArgumentException("An order needs at least one line");
    }
    this.customerId = customerId;
    this.idempotencyKey = idempotencyKey;
    this.cartRevision = cartRevision;
    this.lines.addAll(lines);
    this.amounts = amounts;
    this.promotionCode = promotionCode;
    this.shippingAddress = shippingAddress;
    this.paymentToken = paymentToken;
    change(OrderState.CREATED, null);
    planNextAttempt(Instant.now());
  }

  /** Tells whether a repeated request asks for the same thing as the first one. */
  public boolean matches(Address address, Money total) {
    return shippingAddress.equals(address) && getTotal().equals(total);
  }

  public void planNextAttempt(Instant now) {
    nextAttemptAt = Backoff.nextAttempt(history.getLast().changedAt(), now);
  }

  /** Remembers why the order could not continue, unless another attempt has finished it. */
  public void attemptFailed(String problem) {
    if (state.isUnfinished()) {
      lastProblem = problem;
    }
  }

  /** Gives up on an order that took too long. Its stock and money must then be given back. */
  public void cancelIfLate(Duration limit, Instant now) {
    if (state.isBeingPlaced() && history.getFirst().changedAt().plus(limit).isBefore(now)) {
      startCancelling("We could not finish your order in time.");
    }
  }

  public void stockReserved(UUID reservationId, Instant reservedUntil) {
    moveTo(OrderState.INVENTORY_RESERVED, null);
    this.reservationId = reservationId;
    this.reservedUntil = reservedUntil;
  }

  /** The first reservation may have expired while we waited for the payment. */
  public void replaceReservation(UUID reservationId) {
    if (state != OrderState.PAYMENT_AUTHORIZED) {
      throw new IllegalStateException("Order " + getId() + " is " + state);
    }
    this.reservationId = reservationId;
  }

  public void paymentAuthorized() {
    moveTo(OrderState.PAYMENT_AUTHORIZED, null);
  }

  public void confirm() {
    moveTo(OrderState.CONFIRMED, null);
  }

  public void reject(String reason) {
    moveTo(OrderState.REJECTED, reason);
  }

  /**
   * Starts the cancellation. The order can no longer ship from here on.
   *
   * @return false when it was already cancelled, so nothing changed
   */
  public boolean startCancelling(String reason) {
    if (state == OrderState.CANCELLING || state == OrderState.CANCELLED) {
      return false;
    }
    if (!state.canBeCancelled()) {
      throw new ConflictException("An order that is " + state + " cannot be cancelled.");
    }
    moveTo(OrderState.CANCELLING, reason);
    return true;
  }

  public void finishCancelling() {
    moveTo(OrderState.CANCELLED, null);
  }

  private void moveTo(OrderState next, String reason) {
    if (!state.canBecome(next)) {
      throw new IllegalStateException(
          "Order " + getId() + " is " + state + " and cannot become " + next);
    }
    change(next, reason);
  }

  private void change(OrderState next, String reason) {
    this.state = next;
    lastProblem = null;
    if (next != OrderState.CREATED && next != OrderState.INVENTORY_RESERVED) {
      paymentToken = null;
    }
    history.add(new StateChange(next, reason, Instant.now()));
  }

  public Map<String, Integer> getQuantities() {
    return lines.stream().collect(Collectors.toMap(OrderLine::sku, OrderLine::quantity));
  }

  public UUID getCustomerId() {
    return customerId;
  }

  public UUID getCartRevision() {
    return cartRevision;
  }

  public OrderState getState() {
    return state;
  }

  public List<OrderLine> getLines() {
    return List.copyOf(lines);
  }

  public Amounts getAmounts() {
    return amounts;
  }

  public Money getTotal() {
    return Money.usd(amounts.total());
  }

  public String getPromotionCode() {
    return promotionCode;
  }

  public Address getShippingAddress() {
    return shippingAddress;
  }

  public String getPaymentToken() {
    return paymentToken;
  }

  public UUID getReservationId() {
    return reservationId;
  }

  public Instant getReservedUntil() {
    return reservedUntil;
  }

  public Instant getNextAttemptAt() {
    return nextAttemptAt;
  }

  public String getLastProblem() {
    return lastProblem;
  }

  /** Why the order was rejected or cancelled, or null. */
  public String getLastReason() {
    return history.reversed().stream()
        .map(StateChange::reason)
        .filter(Objects::nonNull)
        .findFirst()
        .orElse(null);
  }

  public List<StateChange> getHistory() {
    return List.copyOf(history);
  }
}
