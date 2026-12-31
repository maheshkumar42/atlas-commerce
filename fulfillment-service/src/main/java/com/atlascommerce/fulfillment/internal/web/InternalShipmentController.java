package com.atlascommerce.fulfillment.internal.web;

import com.atlascommerce.fulfillment.DeliveryAddress;
import com.atlascommerce.fulfillment.ShipmentItem;
import com.atlascommerce.fulfillment.ShipmentRequest;
import com.atlascommerce.fulfillment.ShipmentTracking;
import com.atlascommerce.fulfillment.Shipments;
import com.atlascommerce.platform.Access;
import com.atlascommerce.platform.NotFoundException;
import io.swagger.v3.oas.annotations.Hidden;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * For other services, not for people. Every request is safe to repeat. The folder "contracts"
 * describes them.
 */
@Hidden
@RestController
@RequestMapping("/internal/v1/orders/{orderId}/shipment")
class InternalShipmentController {

  record Request(
      @NotNull UUID warehouseId,
      @NotEmpty List<@NotNull ShipmentItem> items,
      @NotNull DeliveryAddress address) {}

  private final Shipments shipments;

  InternalShipmentController(Shipments shipments) {
    this.shipments = shipments;
  }

  @GetMapping
  @PreAuthorize(Access.TRACK_SHIPMENTS)
  ShipmentTracking find(@PathVariable UUID orderId) {
    return shipments
        .find(orderId)
        .orElseThrow(() -> new NotFoundException("Order " + orderId + " has no shipment yet."));
  }

  @PutMapping
  @PreAuthorize(Access.PROCESS_SHIPMENTS)
  @ResponseStatus(HttpStatus.NO_CONTENT)
  void request(@PathVariable UUID orderId, @Valid @RequestBody Request request) {
    shipments.request(
        new ShipmentRequest(orderId, request.warehouseId(), request.items(), request.address()));
  }

  @PostMapping("/release")
  @PreAuthorize(Access.PROCESS_SHIPMENTS)
  @ResponseStatus(HttpStatus.NO_CONTENT)
  void release(@PathVariable UUID orderId) {
    shipments.release(orderId);
  }

  @PostMapping("/cancellation")
  @PreAuthorize(Access.PROCESS_SHIPMENTS)
  @ResponseStatus(HttpStatus.NO_CONTENT)
  void cancel(@PathVariable UUID orderId) {
    shipments.cancel(orderId);
  }
}
