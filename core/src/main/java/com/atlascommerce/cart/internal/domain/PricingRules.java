package com.atlascommerce.cart.internal.domain;

import com.atlascommerce.cart.CartView.Totals;
import com.atlascommerce.platform.Money;
import java.math.BigDecimal;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Tax and shipping. Both are charged on what the customer pays after the discount.
 *
 * @param taxPercent for example 8.25
 * @param freeShippingFrom orders of at least this amount ship for free
 */
@ConfigurationProperties("atlas.pricing")
public record PricingRules(
    BigDecimal taxPercent, BigDecimal shippingFee, BigDecimal freeShippingFrom) {

  /** Stops the application at startup, because wrong settings would charge wrong amounts. */
  public PricingRules {
    if (taxPercent == null
        || shippingFee == null
        || freeShippingFrom == null
        || taxPercent.signum() < 0
        || shippingFee.signum() < 0
        || freeShippingFrom.signum() < 0) {
      throw new IllegalArgumentException("Every atlas.pricing setting must be zero or more");
    }
  }

  /** Rounds the tax once for the whole order, so rounding errors do not add up per item. */
  public Totals totals(Money subtotal, Money discount) {
    Money discounted = subtotal.minus(discount);
    Money tax = discounted.percent(taxPercent);
    boolean free =
        subtotal.equals(Money.ZERO) || !discounted.isLessThan(Money.usd(freeShippingFrom));
    Money shipping = free ? Money.ZERO : Money.usd(shippingFee);
    return new Totals(subtotal, discount, tax, shipping, discounted.plus(tax).plus(shipping));
  }
}
