package com.atlascommerce.catalog.internal.domain;

import com.atlascommerce.platform.Money;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EntityListeners;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;
import org.hibernate.annotations.Immutable;
import org.hibernate.annotations.UuidGenerator;
import org.springframework.data.annotation.CreatedDate;
import org.springframework.data.jpa.domain.support.AuditingEntityListener;

/** A record that a product's price changed. It is never modified after it is saved. */
@Entity
@Immutable
@Table(schema = "catalog", name = "price_change")
@EntityListeners(AuditingEntityListener.class)
public class PriceChange {

  @Id
  @UuidGenerator(style = UuidGenerator.Style.VERSION_7)
  private UUID id;

  @Column(nullable = false)
  private UUID productId;

  @Column(nullable = false, precision = 12, scale = 2)
  private BigDecimal oldAmount;

  @Column(nullable = false, precision = 12, scale = 2)
  private BigDecimal newAmount;

  @Column(nullable = false, length = 3)
  private String currency;

  @CreatedDate
  @Column(nullable = false)
  private Instant changedAt;

  /** Required by JPA. */
  protected PriceChange() {}

  PriceChange(UUID productId, Money oldPrice, Money newPrice) {
    this.productId = productId;
    this.oldAmount = oldPrice.amount();
    this.newAmount = newPrice.amount();
    this.currency = newPrice.currency();
  }

  public BigDecimal getOldAmount() {
    return oldAmount;
  }

  public BigDecimal getNewAmount() {
    return newAmount;
  }

  public String getCurrency() {
    return currency;
  }

  public Instant getChangedAt() {
    return changedAt;
  }
}
