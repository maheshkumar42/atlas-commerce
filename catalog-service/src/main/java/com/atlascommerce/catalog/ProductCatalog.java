package com.atlascommerce.catalog;

import java.util.Map;
import java.util.Set;

/** Gives other modules the current products and prices. */
public interface ProductCatalog {

  /**
   * Finds products by SKU. Unknown SKUs are missing from the result.
   *
   * <p>Prices come from the database, never from the cache, because customers pay them.
   */
  Map<String, CatalogProduct> find(Set<String> skus);
}
