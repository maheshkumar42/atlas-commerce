package com.atlascommerce.cart;

import com.atlascommerce.platform.Money;
import java.util.List;
import java.util.UUID;

/**
 * A cart with current prices.
 *
 * @param revision changes with every change of the cart. Null if there is no cart.
 * @param promotionCode the code the customer entered, or null
 * @param promotionProblem why the code gives no discount right now, or null
 * @param canBeOrdered false when the cart is empty or has an item we no longer sell
 */
public record CartView(
    UUID revision,
    List<Item> items,
    String promotionCode,
    String promotionProblem,
    Totals totals,
    boolean canBeOrdered) {

  /**
   * One line of the cart.
   *
   * @param available false when we no longer sell it. It is then not part of the totals.
   */
  public record Item(
      String sku, String name, Money unitPrice, int quantity, Money lineTotal, boolean available) {}

  /**
   * What the customer pays. The total is the subtotal minus the discount, plus tax and shipping.
   */
  public record Totals(Money subtotal, Money discount, Money tax, Money shipping, Money total) {}
}
