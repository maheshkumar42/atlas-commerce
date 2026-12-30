package com.atlascommerce.orders.internal.web;

import com.atlascommerce.fulfillment.ShipmentTracking;
import com.atlascommerce.orders.internal.application.OrderProcess;
import com.atlascommerce.orders.internal.application.OrderQueries;
import com.atlascommerce.orders.internal.application.OrderSummary;
import com.atlascommerce.orders.internal.application.OrderView;
import com.atlascommerce.orders.internal.application.PlaceOrder;
import com.atlascommerce.orders.internal.domain.Address;
import com.atlascommerce.platform.Access;
import com.atlascommerce.platform.CurrentUser;
import com.atlascommerce.platform.Money;
import com.atlascommerce.platform.PageRequest;
import com.atlascommerce.platform.PageView;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.PositiveOrZero;
import java.math.BigDecimal;
import java.net.URI;
import java.security.Principal;
import java.util.UUID;
import org.springdoc.core.annotations.ParameterObject;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** A customer's own orders. The customer comes from the access token. */
@RestController
@PreAuthorize(Access.SHOP)
@RequestMapping("/api/v1/orders")
class OrderController {

  record PlaceOrderRequest(
      @NotNull @Valid Address shippingAddress,
      @NotNull @Pattern(regexp = "tok_[A-Za-z0-9_]{1,90}") String paymentToken,
      @NotNull @PositiveOrZero @Digits(integer = 17, fraction = 2) BigDecimal expectedTotal) {}

  private final OrderProcess process;
  private final OrderQueries orders;

  OrderController(OrderProcess process, OrderQueries orders) {
    this.process = process;
    this.orders = orders;
  }

  /**
   * Orders the cart. The Idempotency-Key header is a new UUID for each order, reused only to repeat
   * the same request.
   *
   * <p>Always check the state of the order. CONFIRMED means it is paid. INVENTORY_RESERVED means we
   * are still waiting for the payment. REJECTED and CANCELLED orders have a reason in the history.
   */
  @PostMapping
  ResponseEntity<OrderView> place(
      @RequestHeader("Idempotency-Key") UUID idempotencyKey,
      @Valid @RequestBody PlaceOrderRequest request,
      Principal customer) {
    OrderView order =
        process.place(
            new PlaceOrder(
                CurrentUser.id(customer),
                idempotencyKey,
                request.shippingAddress(),
                request.paymentToken(),
                Money.usd(request.expectedTotal())));
    return ResponseEntity.created(URI.create("/api/v1/orders/" + order.id())).body(order);
  }

  @GetMapping
  PageView<OrderSummary> findAll(
      @Valid @ParameterObject @ModelAttribute PageRequest page, Principal customer) {
    return orders.findOwn(CurrentUser.id(customer), page.page(), page.size());
  }

  @GetMapping("/{id}")
  OrderView get(@PathVariable UUID id, Principal customer) {
    return orders.getOwn(CurrentUser.id(customer), id);
  }

  /** Where the parcel is. */
  @GetMapping("/{id}/shipment")
  ShipmentTracking getShipment(@PathVariable UUID id, Principal customer) {
    return orders.getOwnShipment(CurrentUser.id(customer), id);
  }

  @PostMapping("/{id}/cancel")
  OrderView cancel(@PathVariable UUID id, Principal customer) {
    return process.cancelOwn(CurrentUser.id(customer), id);
  }
}
