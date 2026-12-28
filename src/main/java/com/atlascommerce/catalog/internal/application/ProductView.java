package com.atlascommerce.catalog.internal.application;

import com.atlascommerce.catalog.internal.domain.Money;
import com.atlascommerce.catalog.internal.domain.Product;
import java.time.Instant;
import java.util.UUID;

public record ProductView(
    UUID id,
    String sku,
    String name,
    String description,
    Money price,
    UUID categoryId,
    boolean active,
    long version,
    Instant createdAt,
    Instant updatedAt) {

  static ProductView of(Product product) {
    return new ProductView(
        product.getId(),
        product.getSku().value(),
        product.getName(),
        product.getDescription(),
        product.getPrice(),
        product.getCategory().getId(),
        product.isActive(),
        product.getVersion(),
        product.getCreatedAt(),
        product.getUpdatedAt());
  }
}
