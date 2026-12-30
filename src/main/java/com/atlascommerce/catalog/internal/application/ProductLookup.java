package com.atlascommerce.catalog.internal.application;

import com.atlascommerce.catalog.CatalogProduct;
import com.atlascommerce.catalog.ProductCatalog;
import com.atlascommerce.catalog.internal.persistence.ProductRepository;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class ProductLookup implements ProductCatalog {

  private final ProductRepository products;

  ProductLookup(ProductRepository products) {
    this.products = products;
  }

  @Override
  @Transactional(readOnly = true)
  public Map<String, CatalogProduct> find(Set<String> skus) {
    if (skus.isEmpty()) {
      return Map.of();
    }
    return products.findBySkus(skus).stream()
        .map(product ->
            new CatalogProduct(
                product.getSku().value(),
                product.getName(),
                product.getPrice(),
                product.isActive()))
        .collect(Collectors.toMap(CatalogProduct::sku, Function.identity()));
  }
}
