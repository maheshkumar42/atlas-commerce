package com.atlascommerce.catalog.internal.application;

import com.atlascommerce.catalog.internal.domain.Money;
import com.atlascommerce.catalog.internal.domain.Product;
import java.util.UUID;

/** The short form of a product shown in search results. */
public record ProductSummary(
    UUID id, String sku, String name, Money price, UUID categoryId, String categoryName) {

  static ProductSummary of(Product product) {
    return new ProductSummary(
        product.getId(),
        product.getSku().value(),
        product.getName(),
        product.getPrice(),
        product.getCategory().getId(),
        product.getCategory().getName());
  }
}
