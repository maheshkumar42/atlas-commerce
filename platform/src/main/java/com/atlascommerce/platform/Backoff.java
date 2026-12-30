package com.atlascommerce.platform;

import java.time.Duration;
import java.time.Instant;

/** Decides when to try again. A long outage must not cause endless requests. */
public final class Backoff {

  private static final Duration SHORTEST_WAIT = Duration.ofMinutes(1);
  private static final Duration LONGEST_WAIT = Duration.ofHours(1);

  private Backoff() {}

  /** Waits half as long as the work has been stuck, between a minute and an hour. */
  public static Instant nextAttempt(Instant stuckSince, Instant now) {
    Duration wait = Duration.between(stuckSince, now).dividedBy(2);
    if (wait.compareTo(SHORTEST_WAIT) < 0) {
      wait = SHORTEST_WAIT;
    } else if (wait.compareTo(LONGEST_WAIT) > 0) {
      wait = LONGEST_WAIT;
    }
    return now.plus(wait);
  }
}
