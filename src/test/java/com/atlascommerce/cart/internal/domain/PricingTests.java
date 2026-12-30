package com.atlascommerce.cart.internal.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.atlascommerce.platform.Money;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class PricingTests {

  private static final Instant NOW = Instant.parse("2026-06-01T12:00:00Z");

  private final PricingRules rules =
      new PricingRules(new BigDecimal("8"), new BigDecimal("5.99"), new BigDecimal("50"));

  @ParameterizedTest
  @CsvSource({
    // subtotal, discount, tax, shipping, total
    "  0.00,  0.00, 0.00, 0.00,   0.00",
    " 10.00,  0.00, 0.80, 5.99,  16.79",
    " 49.99,  0.00, 4.00, 5.99,  59.98",
    " 50.00,  0.00, 4.00, 0.00,  54.00",
    // The discount can take an order below the limit for free shipping.
    " 50.00,  0.01, 4.00, 5.99,  59.98",
    "100.00, 20.00, 6.40, 0.00,  86.40",
    "  0.56,  0.00, 0.04, 5.99,   6.59",
    // A free order still pays for shipping.
    " 10.00, 10.00, 0.00, 5.99,   5.99",
  })
  void calculatesTheTotal(
      BigDecimal subtotal,
      BigDecimal discount,
      BigDecimal tax,
      BigDecimal shipping,
      BigDecimal total) {
    var totals = rules.totals(Money.usd(subtotal), Money.usd(discount));

    assertThat(totals.tax()).isEqualTo(Money.usd(tax));
    assertThat(totals.shipping()).isEqualTo(Money.usd(shipping));
    assertThat(totals.total()).isEqualTo(Money.usd(total));
  }

  @Test
  void roundsHalfACentUp() {
    assertThat(usd("0.50").percent(new BigDecimal("1"))).isEqualTo(usd("0.01"));
    assertThat(usd("0.49").percent(new BigDecimal("1"))).isEqualTo(usd("0.00"));
  }

  @Test
  void refusesToStartWithWrongSettings() {
    assertThatThrownBy(() -> new PricingRules(null, BigDecimal.ONE, BigDecimal.ONE))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new PricingRules(new BigDecimal("-1"), BigDecimal.ONE, BigDecimal.ONE))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void aDiscountIsNeverLargerThanTheSubtotal() {
    var tenDollars = promotion(Promotion.Type.AMOUNT, "10", "0");
    var everything = promotion(Promotion.Type.PERCENT, "100", "0");

    assertThat(tenDollars.discount(usd("30.00"), NOW)).isEqualTo(usd("10.00"));
    assertThat(tenDollars.discount(usd("4.00"), NOW)).isEqualTo(usd("4.00"));
    assertThat(everything.discount(usd("4.00"), NOW)).isEqualTo(usd("4.00"));
  }

  @Test
  void aPromotionNeedsItsMinimumAndPeriod() {
    var promotion = promotion(Promotion.Type.PERCENT, "15", "20");
    Instant start = promotion.getStartsAt();
    Instant end = promotion.getEndsAt();

    assertThat(promotion.discount(usd("20.00"), NOW)).isEqualTo(usd("3.00"));
    assertThat(promotion.discount(usd("19.99"), NOW)).isEqualTo(Money.ZERO);
    assertThat(promotion.problem(usd("19.99"), NOW))
        .hasValueSatisfying(text -> assertThat(text).contains("20"));

    assertThat(promotion.isRunning(start)).isTrue();
    assertThat(promotion.isRunning(start.minusMillis(1))).isFalse();
    assertThat(promotion.isRunning(end)).isFalse();

    promotion.deactivate();
    assertThat(promotion.discount(usd("20.00"), NOW)).isEqualTo(Money.ZERO);
  }

  private static Promotion promotion(Promotion.Type type, String value, String minimum) {
    return new Promotion(
        "CODE",
        type,
        new BigDecimal(value),
        new BigDecimal(minimum),
        NOW.minus(Duration.ofDays(1)),
        NOW.plus(Duration.ofDays(1)));
  }

  private static Money usd(String amount) {
    return Money.usd(new BigDecimal(amount));
  }
}
