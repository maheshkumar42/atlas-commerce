package com.atlascommerce.catalog.internal.application;

import com.atlascommerce.catalog.internal.domain.CatalogEntity;
import com.atlascommerce.platform.ConflictException;

final class Versions {

  private Versions() {}

  /** Rejects a change that is based on data the client read before someone else changed it. */
  static void requireMatch(CatalogEntity entity, long expectedVersion) {
    if (entity.getVersion() != expectedVersion) {
      throw new ConflictException("Someone else changed this data. Reload it and try again.");
    }
  }
}
