package com.atlascommerce.catalog.internal.persistence;

import com.atlascommerce.catalog.internal.domain.Product;
import org.springframework.data.jpa.domain.Specification;

/** Counts products, but stops when there are enough. Counting all of them is slow. */
public interface ProductCount {

  /** Returns how many products match, or the maximum if there are more. */
  long countUpTo(int maximum, Specification<Product> specification);
}
