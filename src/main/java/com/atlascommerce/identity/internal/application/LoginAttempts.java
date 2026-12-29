package com.atlascommerce.identity.internal.application;

import com.atlascommerce.identity.internal.domain.Sha256;
import com.atlascommerce.identity.internal.domain.UserAccount;
import com.atlascommerce.identity.internal.persistence.LoginAttemptRepository;
import com.atlascommerce.platform.AuditLog;
import com.atlascommerce.platform.TooManyRequestsException;
import java.time.Duration;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Stops someone from guessing a password, even from many IP addresses.
 *
 * <p>Emails without an account are counted too. Otherwise, being blocked would reveal that an
 * account exists.
 */
@Component
class LoginAttempts {

  static final int LIMIT = 10;
  private static final Duration PERIOD = Duration.ofMinutes(15);

  private final LoginAttemptRepository attempts;
  private final AuditLog audit;
  private final TransactionTemplate transaction;

  LoginAttempts(LoginAttemptRepository attempts, AuditLog audit, TransactionTemplate transaction) {
    this.attempts = attempts;
    this.audit = audit;
    this.transaction = transaction;
  }

  /**
   * Call this before checking a password. Counting afterwards would let many parallel requests
   * through before the first one is counted.
   *
   * @param user the account with this email, or null
   */
  void count(String email, UserAccount user) {
    var result = transaction.execute(status -> countAndRecord(email, user));
    if (result.attempts() > LIMIT) {
      throw new TooManyRequestsException(
          "Too many attempts. Try again later or reset your password.",
          Duration.ofSeconds(result.secondsLeft()));
    }
  }

  private LoginAttemptRepository.Attempts countAndRecord(String email, UserAccount user) {
    var result = attempts.add(hash(email), PERIOD);
    if (result.attempts() == LIMIT + 1) {
      audit.record("login.blocked", user == null ? "unknown" : user.getId(), "");
    }
    return result;
  }

  void clear(String email) {
    attempts.clear(hash(email));
  }

  @Transactional
  void deleteOld() {
    attempts.deleteOlderThan(PERIOD);
  }

  private static byte[] hash(String email) {
    return Sha256.hash(UserAccount.normalize(email));
  }
}
