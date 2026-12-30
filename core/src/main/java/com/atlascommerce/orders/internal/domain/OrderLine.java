package com.atlascommerce.orders.internal.domain;

import com.atlascommerce.platform.Money;
import jakarta.persistence.Embeddable;
import java.math.BigDecimal;

/** A product as it was when the order was placed. Later catalog changes do not affect it. */
@Embeddable
public record OrderLine(String sku, String name, BigDecimal unitPrice, int quantity) {

  public Money lineTotal() {
    return Money.usd(unitPrice).times(quantity);
  }
}
