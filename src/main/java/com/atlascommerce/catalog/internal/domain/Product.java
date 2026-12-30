package com.atlascommerce.catalog.internal.domain;

import com.atlascommerce.platform.BaseEntity;
import com.atlascommerce.platform.Money;
import jakarta.persistence.AttributeOverride;
import jakarta.persistence.Column;
import jakarta.persistence.Embedded;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import java.util.Optional;

/** Something we sell. A product is deactivated rather than deleted, because orders refer to it. */
@Entity
@Table(schema = "catalog", name = "product")
public class Product extends BaseEntity {

  @Embedded
  @AttributeOverride(
      name = "value",
      column = @Column(name = "sku", nullable = false, updatable = false, length = 40))
  private Sku sku;

  @Column(nullable = false, length = 200)
  private String name;

  @Column(nullable = false, length = 5000)
  private String description;

  @Embedded
  @AttributeOverride(
      name = "amount",
      column = @Column(name = "price_amount", nullable = false, precision = 12, scale = 2))
  @AttributeOverride(
      name = "currency",
      column = @Column(name = "price_currency", nullable = false, length = 3))
  private Money price;

  @ManyToOne(fetch = FetchType.LAZY, optional = false)
  @JoinColumn(name = "category_id", nullable = false)
  private Category category;

  @Column(nullable = false)
  private boolean active;

  /** Required by JPA. */
  protected Product() {}

  public Product(Sku sku, String name, String description, Money price, Category category) {
    this.sku = sku;
    this.price = requirePositive(price);
    this.active = true;
    changeDetails(name, description, category);
  }

  public void changeDetails(String newName, String newDescription, Category newCategory) {
    this.name = newName.strip();
    this.description = newDescription.strip();
    this.category = newCategory;
  }

  /** Changes the price and returns the history record, or nothing if the price is the same. */
  public Optional<PriceChange> changePrice(Money newPrice) {
    requirePositive(newPrice);
    if (newPrice.equals(price)) {
      return Optional.empty();
    }
    var change = new PriceChange(getId(), price, newPrice);
    this.price = newPrice;
    return Optional.of(change);
  }

  private static Money requirePositive(Money price) {
    if (price.amount().signum() <= 0) {
      throw new IllegalArgumentException("A product price must be positive");
    }
    return price;
  }

  public void activate() {
    this.active = true;
  }

  public void deactivate() {
    this.active = false;
  }

  public Sku getSku() {
    return sku;
  }

  public String getName() {
    return name;
  }

  public String getDescription() {
    return description;
  }

  public Money getPrice() {
    return price;
  }

  public Category getCategory() {
    return category;
  }

  public boolean isActive() {
    return active;
  }
}
