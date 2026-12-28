package com.atlascommerce.catalog.internal.domain;

import jakarta.persistence.Embeddable;
import java.math.BigDecimal;
import java.math.RoundingMode;

/** An exact amount of money. Amounts always have two decimal places. */
@Embeddable
public record Money(BigDecimal amount, String currency) {

  public Money {
    if (amount == null || !"USD".equals(currency)) {
      throw new IllegalArgumentException("An amount in USD is required");
    }
    // Fails instead of silently rounding when there are more than two decimals.
    amount = amount.setScale(2, RoundingMode.UNNECESSARY);
  }

  public static Money usd(BigDecimal amount) {
    return new Money(amount, "USD");
  }
}
