package com.atlascommerce.payments.internal.domain;

import jakarta.persistence.Embeddable;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import java.time.Instant;
import java.util.UUID;

/**
 * One thing we asked the payment provider to do. It is saved before the provider is called.
 *
 * @param key sent to the provider, which does the work only once for each key
 * @param detail why the provider declined it, or null
 * @param finishedAt null while the result is unknown
 */
@Embeddable
public record Operation(
    UUID key,
    @Enumerated(EnumType.STRING) Type type,
    @Enumerated(EnumType.STRING) Result result,
    String detail,
    Instant startedAt,
    Instant finishedAt) {

  public enum Type {
    AUTHORIZE,
    CAPTURE,
    VOID
  }

  public enum Result {
    PENDING,
    SUCCEEDED,
    DECLINED
  }

  static Operation start(Type type) {
    return new Operation(UUID.randomUUID(), type, Result.PENDING, null, Instant.now(), null);
  }

  Operation finish(Result result, String detail) {
    return new Operation(key, type, result, detail, startedAt, Instant.now());
  }

  boolean isPending() {
    return result == Result.PENDING;
  }
}
