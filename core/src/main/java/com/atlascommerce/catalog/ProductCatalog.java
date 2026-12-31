package com.atlascommerce.catalog;

import java.util.Map;
import java.util.Set;

/** Gives other modules the current products and prices. */
public interface ProductCatalog {

  /**
   * Finds products by SKU. Unknown SKUs are missing from the result.
   *
   * <p>Prices are always the current ones, never from a cache, because customers pay them. Must be
   * called outside a database transaction, because it calls the catalog service.
   */
  Map<String, CatalogProduct> find(Set<String> skus);
}
