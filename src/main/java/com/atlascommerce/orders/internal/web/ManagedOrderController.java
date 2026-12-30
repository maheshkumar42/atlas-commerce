package com.atlascommerce.orders.internal.web;

import com.atlascommerce.fulfillment.ShipmentTracking;
import com.atlascommerce.orders.internal.application.OrderProcess;
import com.atlascommerce.orders.internal.application.OrderQueries;
import com.atlascommerce.orders.internal.application.OrderSummary;
import com.atlascommerce.orders.internal.application.OrderView;
import com.atlascommerce.orders.internal.application.StuckOrder;
import com.atlascommerce.orders.internal.domain.OrderState;
import com.atlascommerce.platform.Access;
import com.atlascommerce.platform.PageRequest;
import com.atlascommerce.platform.PageView;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.UUID;
import org.springdoc.core.annotations.ParameterObject;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** The orders of all customers, for order managers. */
@RestController
@PreAuthorize(Access.MANAGE_ORDERS)
@RequestMapping("/api/v1/managed-orders")
class ManagedOrderController {

  record CancelRequest(@NotBlank @Size(max = 200) String reason) {}

  private final OrderProcess process;
  private final OrderQueries orders;

  ManagedOrderController(OrderProcess process, OrderQueries orders) {
    this.process = process;
    this.orders = orders;
  }

  @GetMapping
  PageView<OrderSummary> findAll(
      @RequestParam(required = false) OrderState state,
      @Valid @ParameterObject @ModelAttribute PageRequest page) {
    return orders.findAll(state, page.page(), page.size());
  }

  /** Orders that could not continue, oldest first. We also try them again without help. */
  @GetMapping("/stuck")
  PageView<StuckOrder> findStuck(@Valid @ParameterObject @ModelAttribute PageRequest page) {
    return orders.findStuck(page.page(), page.size());
  }

  /** Continues an order now instead of waiting for the next attempt. */
  @PostMapping("/{id}/retry")
  OrderView retry(@PathVariable UUID id) {
    return process.retry(id);
  }

  @GetMapping("/{id}")
  OrderView get(@PathVariable UUID id) {
    return orders.get(id);
  }

  @GetMapping("/{id}/shipment")
  ShipmentTracking getShipment(@PathVariable UUID id) {
    return orders.getShipment(id);
  }

  @PostMapping("/{id}/cancel")
  OrderView cancel(@PathVariable UUID id, @Valid @RequestBody CancelRequest request) {
    return process.cancelForCustomer(id, request.reason());
  }
}
