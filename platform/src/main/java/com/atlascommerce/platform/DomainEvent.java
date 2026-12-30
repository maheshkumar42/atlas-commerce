package com.atlascommerce.platform;

import java.util.UUID;

/**
 * A fact that others may react to. Its fields are sent to Kafka as JSON.
 *
 * <p>The fields are a contract. Adding one is safe. For every other change, publish a new type with
 * the next version, because others may still read the old one. Never include personal data.
 */
public interface DomainEvent {

  String topic();

  /** The name and version, such as "order.placed.v1". */
  String type();

  /** Events with the same key arrive in the order in which they happened. */
  UUID key();
}
