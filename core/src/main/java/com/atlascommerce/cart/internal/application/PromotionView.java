package com.atlascommerce.cart.internal.application;

import com.atlascommerce.cart.internal.domain.Promotion;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

public record PromotionView(
    UUID id,
    String code,
    Promotion.Type type,
    BigDecimal value,
    BigDecimal minimumSubtotal,
    Instant startsAt,
    Instant endsAt,
    boolean active) {

  static PromotionView of(Promotion promotion) {
    return new PromotionView(
        promotion.getId(),
        promotion.getCode(),
        promotion.getType(),
        promotion.getValue(),
        promotion.getMinimumSubtotal(),
        promotion.getStartsAt(),
        promotion.getEndsAt(),
        promotion.isActive());
  }
}
