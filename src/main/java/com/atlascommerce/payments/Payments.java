package com.atlascommerce.payments;

import com.atlascommerce.platform.Money;
import java.util.UUID;

/**
 * Handles the one payment of each order. Every method is safe to repeat, and must be called outside
 * a database transaction, because it calls the payment provider.
 */
public interface Payments {

  /**
   * Holds the money on the customer's card. Call it again after {@link PaymentStatus#UNKNOWN}: the
   * money is never held twice.
   *
   * @param token stands for the card. The provider gave it to the customer's browser.
   */
  PaymentStatus authorize(UUID orderId, Money amount, String token);

  /**
   * Takes the money that is held, when the order is ready to ship. Call it again after {@link
   * PaymentStatus#UNKNOWN}: the money is never taken twice. Calling it after {@link
   * PaymentStatus#DECLINED} is a new attempt.
   */
  PaymentStatus capture(UUID orderId);

  /**
   * Makes sure that no money is held for the order, now or later.
   *
   * @return false when the provider has not confirmed it yet. Call it again later.
   */
  boolean cancel(UUID orderId, Money amount);
}
