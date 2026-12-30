package com.atlascommerce.catalog.internal.application;

import com.atlascommerce.catalog.internal.domain.PriceChange;
import java.math.BigDecimal;
import java.time.Instant;

public record PriceChangeView(
    BigDecimal oldAmount, BigDecimal newAmount, String currency, Instant changedAt) {

  static PriceChangeView of(PriceChange change) {
    return new PriceChangeView(
        change.getOldAmount(), change.getNewAmount(), change.getCurrency(), change.getChangedAt());
  }
}
