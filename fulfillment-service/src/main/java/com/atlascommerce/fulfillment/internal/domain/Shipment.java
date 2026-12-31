package com.atlascommerce.fulfillment.internal.domain;

import com.atlascommerce.fulfillment.DeliveryAddress;
import com.atlascommerce.fulfillment.ShipmentItem;
import com.atlascommerce.fulfillment.ShipmentRequest;
import com.atlascommerce.platform.BaseEntity;
import com.atlascommerce.platform.ConflictException;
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
import java.util.UUID;

/**
 * The one parcel of an order, from the shelf to the customer.
 *
 * <p>Repeating a step that was just done changes nothing. Any other step out of order is refused.
 */
@Entity
@Table(schema = "fulfillment", name = "shipment")
public class Shipment extends BaseEntity {

  @Column(nullable = false, updatable = false)
  private UUID orderId;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false, length = 20)
  private ShipmentState state;

  /** Null only if the order was cancelled before the shipment was requested. */
  @Column(updatable = false)
  private UUID warehouseId;

  /** Null only if the order was cancelled before the shipment was requested. */
  @Embedded private DeliveryAddress address;

  @ElementCollection
  @CollectionTable(
      schema = "fulfillment",
      name = "shipment_item",
      joinColumns = @JoinColumn(name = "shipment_id"))
  @OrderColumn(name = "position")
  private List<ShipmentItem> items = new ArrayList<>();

  /** Who collects the items, so that two people never pack the same order. */
  private UUID pickerId;

  @Column(length = 50)
  private String carrier;

  @Column(length = 40)
  private String trackingNumber;

  @ElementCollection
  @CollectionTable(
      schema = "fulfillment",
      name = "shipment_update",
      joinColumns = @JoinColumn(name = "shipment_id"))
  @OrderColumn(name = "position")
  private List<ShipmentUpdate> updates = new ArrayList<>();

  /** Required by JPA. */
  protected Shipment() {}

  private Shipment(UUID orderId, ShipmentState state) {
    this.orderId = orderId;
    change(state, null);
  }

  public static Shipment requested(ShipmentRequest request) {
    if (request.items().isEmpty()) {
      throw new IllegalArgumentException("A shipment needs at least one item");
    }
    var shipment = new Shipment(request.orderId(), ShipmentState.REQUESTED);
    shipment.warehouseId = request.warehouseId();
    shipment.address = request.address();
    shipment.items.addAll(request.items());
    return shipment;
  }

  /** Remembers the cancellation, so that a request that arrives late has no effect. */
  public static Shipment cancelledBeforeItStarted(UUID orderId) {
    return new Shipment(orderId, ShipmentState.CANCELLED);
  }

  public void startPicking(UUID picker) {
    if (state == ShipmentState.PICKING && !picker.equals(pickerId)) {
      throw new ConflictException("Someone else is already picking this shipment.");
    }
    moveTo(ShipmentState.PICKING, null);
    pickerId = picker;
  }

  public void pack() {
    moveTo(ShipmentState.PACKED, null);
  }

  /** The order is paid. Does nothing if the parcel has already left. */
  public void release() {
    if (carrier == null) {
      moveTo(ShipmentState.READY_TO_SHIP, null);
    }
  }

  public void ship(String carrier, String trackingNumber) {
    if (state == ShipmentState.PACKED) {
      throw new ConflictException("The payment is not finished yet. Try again in a moment.");
    }
    if (state == ShipmentState.SHIPPED
        && !(carrier.equals(this.carrier) && trackingNumber.equals(this.trackingNumber))) {
      throw new ConflictException("This shipment has already left with another tracking number.");
    }
    moveTo(ShipmentState.SHIPPED, null);
    this.carrier = carrier;
    this.trackingNumber = trackingNumber;
  }

  /** Adds news from the carrier, such as a delivery that will be tried again. */
  public void addNote(String note) {
    if (state != ShipmentState.SHIPPED) {
      throw new ConflictException("A shipment that is " + state + " is not on its way.");
    }
    change(state, note);
  }

  public void deliver() {
    moveTo(ShipmentState.DELIVERED, null);
  }

  public void failDelivery(String reason) {
    moveTo(ShipmentState.DELIVERY_FAILED, reason);
  }

  public void cancel() {
    moveTo(ShipmentState.CANCELLED, null);
  }

  private void moveTo(ShipmentState next, String note) {
    if (state == next) {
      return;
    }
    if (!state.canBecome(next)) {
      throw new ConflictException("A shipment that is " + state + " cannot become " + next + ".");
    }
    change(next, note);
  }

  private void change(ShipmentState next, String note) {
    state = next;
    updates.add(new ShipmentUpdate(next, note, Instant.now()));
  }

  public UUID getOrderId() {
    return orderId;
  }

  public ShipmentState getState() {
    return state;
  }

  public UUID getWarehouseId() {
    return warehouseId;
  }

  public DeliveryAddress getAddress() {
    return address;
  }

  public List<ShipmentItem> getItems() {
    return List.copyOf(items);
  }

  public UUID getPickerId() {
    return pickerId;
  }

  public String getCarrier() {
    return carrier;
  }

  public String getTrackingNumber() {
    return trackingNumber;
  }

  public List<ShipmentUpdate> getUpdates() {
    return List.copyOf(updates);
  }
}
