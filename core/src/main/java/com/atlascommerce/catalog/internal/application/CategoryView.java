package com.atlascommerce.catalog.internal.application;

import com.atlascommerce.catalog.internal.domain.Category;
import java.util.UUID;

public record CategoryView(UUID id, String name, long version) {

  static CategoryView of(Category category) {
    return new CategoryView(category.getId(), category.getName(), category.getVersion());
  }
}
