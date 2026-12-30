package com.atlascommerce.catalog;

import com.atlascommerce.platform.Money;

/**
 * A product as other modules see it.
 *
 * @param active false when it is no longer sold
 */
public record CatalogProduct(String sku, String name, Money price, boolean active) {}
