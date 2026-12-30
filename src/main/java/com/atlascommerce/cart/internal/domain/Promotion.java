package com.atlascommerce.cart.internal.domain;

import com.atlascommerce.platform.BaseEntity;
import com.atlascommerce.platform.Money;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Optional;

/**
 * A discount code.
 *
 * <p>Its terms never change, so customers get what they were promised. To change them, deactivate
 * it and create a new code.
 */
@Entity
@Table(schema = "cart", name = "promotion")
public class Promotion extends BaseEntity {

  public static final String CODE_FORMAT = "[A-Z0-9][A-Z0-9-]{2,29}";

  public enum Type {
    PERCENT,
    AMOUNT
  }

  @Column(nullable = false, updatable = false, length = 30)
  private String code;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false, updatable = false, length = 20)
  private Type type;

  @Column(nullable = false, updatable = false, precision = 12, scale = 2)
  private BigDecimal value;

  @Column(nullable = false, updatable = false, precision = 12, scale = 2)
  private BigDecimal minimumSubtotal;

  @Column(nullable = false, updatable = false)
  private Instant startsAt;

  @Column(nullable = false, updatable = false)
  private Instant endsAt;

  @Column(nullable = false)
  private boolean active;

  /** Required by JPA. */
  protected Promotion() {}

  public Promotion(
      String code,
      Type type,
      BigDecimal value,
      BigDecimal minimumSubtotal,
      Instant startsAt,
      Instant endsAt) {
    this.code = code;
    this.type = type;
    this.value = value;
    this.minimumSubtotal = minimumSubtotal;
    this.startsAt = startsAt;
    this.endsAt = endsAt;
    this.active = true;
  }

  public void deactivate() {
    this.active = false;
  }

  public boolean isRunning(Instant now) {
    return active && !now.isBefore(startsAt) && now.isBefore(endsAt);
  }

  /** Explains why the code gives no discount, or returns nothing if it does. */
  public Optional<String> problem(Money subtotal, Instant now) {
    if (!isRunning(now)) {
      return Optional.of("This code is not valid at the moment.");
    }
    if (subtotal.isLessThan(Money.usd(minimumSubtotal))) {
      return Optional.of("This code needs a subtotal of at least " + minimumSubtotal + " USD.");
    }
    return Optional.empty();
  }

  /** The discount is never larger than the subtotal. */
  public Money discount(Money subtotal, Instant now) {
    if (problem(subtotal, now).isPresent()) {
      return Money.ZERO;
    }
    Money discount = type == Type.PERCENT ? subtotal.percent(value) : Money.usd(value);
    return subtotal.isLessThan(discount) ? subtotal : discount;
  }

  public String getCode() {
    return code;
  }

  public Type getType() {
    return type;
  }

  public BigDecimal getValue() {
    return value;
  }

  public BigDecimal getMinimumSubtotal() {
    return minimumSubtotal;
  }

  public Instant getStartsAt() {
    return startsAt;
  }

  public Instant getEndsAt() {
    return endsAt;
  }

  public boolean isActive() {
    return active;
  }
}
