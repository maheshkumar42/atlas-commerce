package com.atlascommerce.orders.internal.domain;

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
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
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

  private UUID reservationId;

  private Instant reservedUntil;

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
      Address shippingAddress) {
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
    change(OrderState.CREATED, null);
  }

  /** Tells whether a repeated request asks for the same thing as the first one. */
  public boolean matches(Address address, Money total) {
    return shippingAddress.equals(address) && getTotal().equals(total);
  }

  public void stockReserved(UUID reservationId, Instant reservedUntil) {
    moveTo(OrderState.INVENTORY_RESERVED, null);
    this.reservationId = reservationId;
    this.reservedUntil = reservedUntil;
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

  /** The time to pay is over, and the stock is no longer held. */
  public boolean isUnpaidTooLong(Instant now) {
    return state == OrderState.INVENTORY_RESERVED && !now.isBefore(reservedUntil);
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

  public UUID getReservationId() {
    return reservationId;
  }

  public Instant getReservedUntil() {
    return reservedUntil;
  }

  public List<StateChange> getHistory() {
    return List.copyOf(history);
  }
}
