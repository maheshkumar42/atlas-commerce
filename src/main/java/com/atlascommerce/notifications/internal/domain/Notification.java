package com.atlascommerce.notifications.internal.domain;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

/**
 * An email about one event. It contains no address, because that belongs to the identity module.
 *
 * @param id the ID of the event
 * @param detail the reason or the amount, or null
 * @param pendingSince when we started trying to send it
 * @param nextAttemptAt null unless it is pending
 * @param lastProblem why the last attempt failed, or null
 */
public record Notification(
    UUID id,
    UUID orderId,
    NotificationType type,
    String detail,
    State state,
    int attempts,
    Instant pendingSince,
    Instant nextAttemptAt,
    String lastProblem,
    Instant createdAt,
    Instant sentAt) {

  /** News that is older than this confuses more than it helps. */
  private static final Duration GIVE_UP_AFTER = Duration.ofHours(24);

  public enum State {
    PENDING,
    SENT,
    FAILED
  }

  public boolean isTooLate(Instant now) {
    return pendingSince.plus(GIVE_UP_AFTER).isBefore(now);
  }
}
