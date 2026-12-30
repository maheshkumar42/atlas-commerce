package com.atlascommerce.platform;

public final class Versions {

  private Versions() {}

  /** Rejects a change that is based on data the client read before someone else changed it. */
  public static void requireMatch(BaseEntity entity, long expectedVersion) {
    if (entity.getVersion() != expectedVersion) {
      throw new ConflictException("Someone else changed this data. Reload it and try again.");
    }
  }
}
