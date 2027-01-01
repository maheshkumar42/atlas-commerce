package com.atlascommerce.payments.internal.domain;

import jakarta.persistence.Embeddable;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import java.nio.charset.StandardCharsets;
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

  /**
   * For what an order needs only once. The key always follows from the order, and is not random. So
   * we ask with the same key if we had to restore an older database and forgot that we asked.
   */
  static Operation startOnce(UUID orderId, Type type) {
    byte[] name = (orderId + ":" + type).getBytes(StandardCharsets.UTF_8);
    return start(UUID.nameUUIDFromBytes(name), type);
  }

  static Operation start(UUID key, Type type) {
    return new Operation(key, type, Result.PENDING, null, Instant.now(), null);
  }

  Operation finish(Result result, String detail) {
    return new Operation(key, type, result, detail, startedAt, Instant.now());
  }

  boolean isPending() {
    return result == Result.PENDING;
  }
}
