package com.atlascommerce.fulfillment.internal.application;

import com.atlascommerce.fulfillment.internal.domain.Shipment;
import com.atlascommerce.fulfillment.internal.domain.ShipmentState;
import com.atlascommerce.fulfillment.internal.persistence.ShipmentRepository;
import com.atlascommerce.platform.AuditLog;
import com.atlascommerce.platform.NotFoundException;
import com.atlascommerce.platform.PageView;
import java.util.UUID;
import java.util.function.Consumer;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** What people in the warehouse do with shipments. */
@Service
@Transactional
public class WarehouseWork {

  private final ShipmentRepository shipments;
  private final ShipmentEvents events;
  private final AuditLog audit;

  WarehouseWork(ShipmentRepository shipments, ShipmentEvents events, AuditLog audit) {
    this.shipments = shipments;
    this.events = events;
    this.audit = audit;
  }

  /**
   * Finds shipments, oldest first.
   *
   * @param state only shipments in this state, or null for all
   * @param warehouseId only shipments from this warehouse, or null for all
   */
  @Transactional(readOnly = true)
  public PageView<ShipmentSummary> findAll(
      ShipmentState state, UUID warehouseId, int page, int size) {
    var oldestFirst = PageRequest.of(page, size, Sort.by("id"));
    return PageView.of(shipments.find(state, warehouseId, oldestFirst).map(ShipmentSummary::of));
  }

  @Transactional(readOnly = true)
  public ShipmentView get(UUID id) {
    return shipments.findById(id).map(ShipmentView::of).orElseThrow(() -> notFound(id));
  }

  public ShipmentView startPicking(UUID id, UUID picker) {
    return change(id, "shipment.picking", shipment -> shipment.startPicking(picker));
  }

  public ShipmentView pack(UUID id) {
    return change(id, "shipment.packed", Shipment::pack);
  }

  public ShipmentView ship(UUID id, String carrier, String trackingNumber) {
    return change(id, "shipment.shipped", shipment -> shipment.ship(carrier, trackingNumber));
  }

  public ShipmentView addNote(UUID id, String note) {
    return change(id, "shipment.noted", shipment -> shipment.addNote(note));
  }

  public ShipmentView deliver(UUID id) {
    return change(id, "shipment.delivered", Shipment::deliver);
  }

  public ShipmentView failDelivery(UUID id, String reason) {
    return change(id, "shipment.delivery-failed", shipment -> shipment.failDelivery(reason));
  }

  /** Repeating a step that was already done records and publishes nothing. */
  private ShipmentView change(UUID id, String action, Consumer<Shipment> change) {
    Shipment shipment = shipments.findAndLock(id).orElseThrow(() -> notFound(id));
    ShipmentState before = shipment.getState();
    int updates = shipment.getUpdates().size();
    change.accept(shipment);
    if (shipment.getUpdates().size() > updates) {
      audit.record(action, id, "Order " + shipment.getOrderId());
      events.publishChange(before, shipment);
    }
    return ShipmentView.of(shipment);
  }

  private static NotFoundException notFound(UUID id) {
    return new NotFoundException("Shipment " + id + " does not exist.");
  }
}
