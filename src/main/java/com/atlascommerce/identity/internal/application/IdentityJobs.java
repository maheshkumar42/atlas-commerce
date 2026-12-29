package com.atlascommerce.identity.internal.application;

import com.atlascommerce.identity.internal.persistence.LoginSessionRepository;
import com.atlascommerce.identity.internal.persistence.PasswordResetRepository;
import java.time.Instant;
import java.util.concurrent.TimeUnit;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** Deletes data that is no longer needed. Running it on several servers at once is safe. */
@Component
class IdentityJobs {

  private final LoginSessionRepository sessions;
  private final PasswordResetRepository resets;
  private final LoginAttempts attempts;

  IdentityJobs(
      LoginSessionRepository sessions, PasswordResetRepository resets, LoginAttempts attempts) {
    this.sessions = sessions;
    this.resets = resets;
    this.attempts = attempts;
  }

  @Scheduled(initialDelay = 1, fixedDelay = 60, timeUnit = TimeUnit.MINUTES)
  @Transactional
  public void deleteExpired() {
    Instant now = Instant.now();
    sessions.deleteExpired(now);
    resets.deleteExpired(now);
    attempts.deleteOld();
  }
}
