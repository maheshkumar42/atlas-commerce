package com.atlascommerce.fulfillment.internal.application;

import com.atlascommerce.fulfillment.ShipmentRequest;
import com.atlascommerce.fulfillment.ShipmentTracking;
import com.atlascommerce.fulfillment.Shipments;
import com.atlascommerce.fulfillment.internal.domain.Shipment;
import com.atlascommerce.fulfillment.internal.persistence.ShipmentRepository;
import com.atlascommerce.platform.Constraints;
import com.atlascommerce.platform.NotFoundException;
import java.util.Optional;
import java.util.UUID;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/** What the orders module can do with shipments. */
@Service
class OrderShipments implements Shipments {

  private final ShipmentRepository shipments;
  private final TransactionTemplate transaction;

  OrderShipments(ShipmentRepository shipments, TransactionTemplate transaction) {
    this.shipments = shipments;
    this.transaction = transaction;
  }

  @Override
  public void request(ShipmentRequest request) {
    createIfMissing(request.orderId(), Shipment.requested(request));
  }

  @Override
  public void release(UUID orderId) {
    transaction.executeWithoutResult(status -> lock(orderId).release());
  }

  @Override
  public void cancel(UUID orderId) {
    createIfMissing(orderId, Shipment.cancelledBeforeItStarted(orderId));
    transaction.executeWithoutResult(status -> lock(orderId).cancel());
  }

  @Override
  public Optional<ShipmentTracking> find(UUID orderId) {
    return transaction.execute(
        status -> shipments.findByOrderId(orderId).map(OrderShipments::tracking));
  }

  private void createIfMissing(UUID orderId, Shipment shipment) {
    try {
      transaction.executeWithoutResult(status -> {
        if (shipments.findByOrderId(orderId).isEmpty()) {
          shipments.saveAndFlush(shipment);
        }
      });
    } catch (DataIntegrityViolationException e) {
      // Otherwise another thread created it at the same moment.
      if (!Constraints.isViolated("uk_shipment_order", e)) {
        throw e;
      }
    }
  }

  private Shipment lock(UUID orderId) {
    return shipments
        .findAndLockByOrder(orderId)
        .orElseThrow(() -> new NotFoundException("Order " + orderId + " has no shipment."));
  }

  private static ShipmentTracking tracking(Shipment shipment) {
    return new ShipmentTracking(
        shipment.getState().name(),
        shipment.getCarrier(),
        shipment.getTrackingNumber(),
        shipment.getUpdates().stream()
            .map(update ->
                new ShipmentTracking.Update(
                    update.state().name(), update.note(), update.happenedAt()))
            .toList());
  }
}
