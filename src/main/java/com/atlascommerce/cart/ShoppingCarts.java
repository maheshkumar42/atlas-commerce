package com.atlascommerce.cart;

import java.util.UUID;

/** Lets the orders module turn a cart into an order. */
public interface ShoppingCarts {

  /** Returns the cart with current prices. All of it comes from the same moment. */
  CartView get(UUID customerId);

  /**
   * Empties the cart after it was ordered. Does nothing if the customer changed it since then, or
   * if it is already empty.
   */
  void clearIfUnchanged(UUID customerId, UUID revision);
}
