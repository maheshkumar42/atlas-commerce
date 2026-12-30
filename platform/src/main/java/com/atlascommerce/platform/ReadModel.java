package com.atlascommerce.platform;

/** A consumer that only builds data from events, so the data can be deleted and built again. */
public interface ReadModel extends EventConsumer {

  /** Deletes all of its data. */
  void clear();
}
