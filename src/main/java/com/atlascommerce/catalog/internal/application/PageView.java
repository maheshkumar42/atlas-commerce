package com.atlascommerce.catalog.internal.application;

import java.util.List;
import org.springframework.data.domain.Page;

/** One page of results in a stable format that does not depend on Spring Data. */
public record PageView<T>(List<T> items, int page, int size, long totalItems, int totalPages) {

  static <T> PageView<T> of(Page<T> page) {
    return new PageView<>(
        page.getContent(),
        page.getNumber(),
        page.getSize(),
        page.getTotalElements(),
        page.getTotalPages());
  }
}
