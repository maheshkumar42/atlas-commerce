package com.atlascommerce.fulfillment.internal.web;

import com.atlascommerce.fulfillment.ShipmentTracking;
import com.atlascommerce.fulfillment.Shipments;
import com.atlascommerce.platform.Access;
import com.atlascommerce.platform.NotFoundException;
import io.swagger.v3.oas.annotations.Hidden;
import java.util.UUID;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

/** For other services, not for people. The folder "contracts" describes the answer. */
@Hidden
@RestController
@PreAuthorize(Access.TRACK_SHIPMENTS)
class InternalShipmentController {

  private final Shipments shipments;

  InternalShipmentController(Shipments shipments) {
    this.shipments = shipments;
  }

  @GetMapping("/internal/v1/orders/{orderId}/shipment")
  ShipmentTracking find(@PathVariable UUID orderId) {
    return shipments
        .find(orderId)
        .orElseThrow(() -> new NotFoundException("Order " + orderId + " has no shipment yet."));
  }
}
