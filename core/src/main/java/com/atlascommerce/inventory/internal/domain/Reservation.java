package com.atlascommerce.inventory.internal.domain;

import com.atlascommerce.platform.BaseEntity;
import jakarta.persistence.CollectionTable;
import jakarta.persistence.Column;
import jakarta.persistence.ElementCollection;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.MapKeyColumn;
import jakarta.persistence.Table;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.HashMap;
import java.util.Map;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.UUID;

/** Units held for one order in one warehouse. */
@Entity
@Table(schema = "inventory", name = "reservation")
public class Reservation extends BaseEntity {

  public static final Duration TIME_LIMIT = Duration.ofMinutes(15);

  @Column(nullable = false, updatable = false)
  private UUID orderId;

  @Column(nullable = false, updatable = false)
  private UUID warehouseId;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false, length = 20)
  private ReservationState state;

  @Column(nullable = false, updatable = false)
  private Instant expiresAt;

  @ElementCollection
  @CollectionTable(
      schema = "inventory",
      name = "reservation_item",
      joinColumns = @JoinColumn(name = "reservation_id"))
  @MapKeyColumn(name = "sku", length = 40)
  @Column(name = "quantity", nullable = false)
  private Map<String, Integer> quantities = new HashMap<>();

  /** Required by JPA. */
  protected Reservation() {}

  public Reservation(UUID orderId, UUID warehouseId, Map<String, Integer> quantities, Instant now) {
    if (quantities.isEmpty() || quantities.values().stream().anyMatch(quantity -> quantity <= 0)) {
      throw new IllegalArgumentException("A reservation needs items with positive quantities");
    }
    this.orderId = orderId;
    this.warehouseId = warehouseId;
    this.quantities.putAll(quantities);
    // PostgreSQL stores microseconds, so a more precise time would change when it is saved.
    this.expiresAt = now.plus(TIME_LIMIT).truncatedTo(ChronoUnit.MICROS);
    this.state = ReservationState.ACTIVE;
  }

  /** Changes the state, or fails if the state machine does not allow it. */
  public void moveTo(ReservationState next) {
    if (!state.canBecome(next)) {
      throw new IllegalStateException(
          "Reservation " + getId() + " is " + state + " and cannot become " + next);
    }
    this.state = next;
  }

  /** A confirmed reservation is never overdue. */
  public boolean isOverdue(Instant now) {
    return state == ReservationState.ACTIVE && !now.isBefore(expiresAt);
  }

  public UUID getOrderId() {
    return orderId;
  }

  public UUID getWarehouseId() {
    return warehouseId;
  }

  public ReservationState getState() {
    return state;
  }

  public Instant getExpiresAt() {
    return expiresAt;
  }

  /** Units per SKU, always in SKU order, so that stock rows are always locked in the same order. */
  public SortedMap<String, Integer> getQuantities() {
    return new TreeMap<>(quantities);
  }
}
