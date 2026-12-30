package com.atlascommerce.orders.internal.domain;

import jakarta.persistence.Embeddable;
import java.math.BigDecimal;

/** What the customer agreed to pay, in USD. */
@Embeddable
public record Amounts(
    BigDecimal subtotal,
    BigDecimal discount,
    BigDecimal tax,
    BigDecimal shipping,
    BigDecimal total) {}
