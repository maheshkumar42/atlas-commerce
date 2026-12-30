package com.atlascommerce.platform;

import jakarta.persistence.Embeddable;
import java.math.BigDecimal;
import java.math.RoundingMode;

/** An exact amount of money. Amounts always have two decimal places. */
@Embeddable
public record Money(BigDecimal amount, String currency) {

  public static final Money ZERO = usd(BigDecimal.ZERO);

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

  public Money plus(Money other) {
    return usd(amount.add(other.amount));
  }

  public Money minus(Money other) {
    return usd(amount.subtract(other.amount));
  }

  public Money times(int quantity) {
    return usd(amount.multiply(BigDecimal.valueOf(quantity)));
  }

  /** Rounds to the nearest cent, and half a cent up. */
  public Money percent(BigDecimal percent) {
    return usd(amount.multiply(percent).movePointLeft(2).setScale(2, RoundingMode.HALF_UP));
  }

  public boolean isLessThan(Money other) {
    return amount.compareTo(other.amount) < 0;
  }
}
