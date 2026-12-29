package com.atlascommerce.catalog.internal.application;

import com.atlascommerce.catalog.internal.domain.Product;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Locale;
import java.util.UUID;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;

/** What a customer is looking for. Every filter is optional and may be null. */
public record ProductSearch(
    String text,
    UUID categoryId,
    BigDecimal minPrice,
    BigDecimal maxPrice,
    Order order,
    int page,
    int size) {

  /**
   * The only supported orders, so clients cannot sort by arbitrary columns.
   *
   * <p>The ID breaks ties. Without it, equal prices could repeat or vanish between pages. It uses
   * the same direction as the first column, so one index serves both directions.
   */
  public enum Order {
    NEWEST(Sort.by("createdAt", "id").descending()),
    NAME(Sort.by("name", "id")),
    PRICE_ASC(Sort.by("price.amount", "id")),
    PRICE_DESC(Sort.by("price.amount", "id").descending());

    private final Sort sort;

    Order(Sort sort) {
      this.sort = sort;
    }
  }

  Pageable pageable() {
    return PageRequest.of(page, size, order.sort);
  }

  Specification<Product> specification() {
    return (product, query, cb) -> {
      var filters = new ArrayList<jakarta.persistence.criteria.Predicate>();
      filters.add(cb.isTrue(product.get("active")));
      if (text != null && !text.isBlank()) {
        String pattern = "%" + escapeWildcards(text.strip().toLowerCase(Locale.ROOT)) + "%";
        filters.add(
            cb.or(
                cb.like(cb.lower(product.get("name")), pattern, '\\'),
                cb.like(cb.lower(product.get("sku").get("value")), pattern, '\\')));
      }
      if (categoryId != null) {
        filters.add(cb.equal(product.get("category").get("id"), categoryId));
      }
      if (minPrice != null) {
        filters.add(cb.greaterThanOrEqualTo(product.get("price").get("amount"), minPrice));
      }
      if (maxPrice != null) {
        filters.add(cb.lessThanOrEqualTo(product.get("price").get("amount"), maxPrice));
      }
      return cb.and(filters);
    };
  }

  /** Makes "100%" search for a percent sign instead of matching everything. */
  private static String escapeWildcards(String text) {
    return text.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
  }
}
