package com.atlascommerce.orders.internal.application;

import java.util.UUID;

/** Lets the tests of the platform continue an order. */
public class OrderTracing {

  private final OrderProcess process;

  OrderTracing(OrderProcess process) {
    this.process = process;
  }

  public void resume(UUID order) {
    process.resume(order);
  }
}
