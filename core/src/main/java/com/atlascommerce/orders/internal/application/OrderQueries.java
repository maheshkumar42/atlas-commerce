package com.atlascommerce.orders.internal.application;

import com.atlascommerce.fulfillment.ShipmentTracking;
import com.atlascommerce.fulfillment.Shipments;
import com.atlascommerce.orders.internal.domain.OrderState;
import com.atlascommerce.orders.internal.persistence.OrderRepository;
import com.atlascommerce.platform.NotFoundException;
import com.atlascommerce.platform.PageView;
import java.util.UUID;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional(readOnly = true)
public class OrderQueries {

  /** IDs increase over time, so this is also the order in which they were placed. */
  private static final Sort NEWEST_FIRST = Sort.by("id").descending();

  private final OrderRepository orders;
  private final Shipments shipments;

  OrderQueries(OrderRepository orders, Shipments shipments) {
    this.orders = orders;
    this.shipments = shipments;
  }

  /** Someone else's order looks the same as one that does not exist. */
  public OrderView getOwn(UUID customerId, UUID id) {
    return orders
        .findByIdAndCustomerId(id, customerId)
        .map(OrderView::of)
        .orElseThrow(() -> notFound(id));
  }

  public OrderView get(UUID id) {
    return orders.findById(id).map(OrderView::of).orElseThrow(() -> notFound(id));
  }

  /** Holds no database connection while the fulfillment service answers. */
  @Transactional(propagation = Propagation.NOT_SUPPORTED)
  public ShipmentTracking getOwnShipment(UUID customerId, UUID id) {
    if (!orders.existsByIdAndCustomerId(id, customerId)) {
      throw notFound(id);
    }
    return getShipment(id);
  }

  @Transactional(propagation = Propagation.NOT_SUPPORTED)
  public ShipmentTracking getShipment(UUID id) {
    return shipments
        .find(id)
        .orElseThrow(() -> new NotFoundException("Order " + id + " has no shipment yet."));
  }

  public PageView<OrderSummary> findOwn(UUID customerId, int page, int size) {
    var request = PageRequest.of(page, size, NEWEST_FIRST);
    return PageView.of(orders.findByCustomerId(customerId, request).map(OrderSummary::of));
  }

  /**
   * Finds the orders of all customers.
   *
   * @param state only orders in this state, or null for all
   */
  public PageView<OrderSummary> findAll(OrderState state, int page, int size) {
    var request = PageRequest.of(page, size, NEWEST_FIRST);
    var found = state == null ? orders.findAll(request) : orders.findByState(state, request);
    return PageView.of(found.map(OrderSummary::of));
  }

  /** Finds orders that could not continue. We try them again, but they may need help. */
  public PageView<StuckOrder> findStuck(int page, int size) {
    var oldestFirst = PageRequest.of(page, size, NEWEST_FIRST.reverse());
    return PageView.of(orders.findByLastProblemNotNull(oldestFirst).map(StuckOrder::of));
  }

  static NotFoundException notFound(UUID id) {
    return new NotFoundException("Order " + id + " does not exist.");
  }
}
