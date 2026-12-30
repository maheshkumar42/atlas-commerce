package com.atlascommerce.identity.internal.application;

import com.atlascommerce.identity.internal.domain.PasswordReset;
import com.atlascommerce.identity.internal.domain.SecretToken;
import com.atlascommerce.identity.internal.domain.UserAccount;
import com.atlascommerce.identity.internal.persistence.LoginSessionRepository;
import com.atlascommerce.identity.internal.persistence.PasswordResetRepository;
import com.atlascommerce.identity.internal.persistence.UserRepository;
import com.atlascommerce.platform.AuditLog;
import com.atlascommerce.platform.ConflictException;
import com.atlascommerce.platform.NotFoundException;
import java.time.Instant;
import java.util.UUID;
import org.springframework.scheduling.annotation.Async;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Changes and resets passwords. Both end every login of the user, because a password is often
 * changed when somebody else knows it.
 *
 * <p>Hashing and email are slow, so they run outside the transactions.
 */
@Service
public class PasswordService {

  private final UserRepository users;
  private final LoginSessionRepository sessions;
  private final PasswordResetRepository resets;
  private final LoginAttempts attempts;
  private final PasswordEncoder passwords;
  private final AccountEmails emails;
  private final AuditLog audit;
  private final TransactionTemplate transaction;

  PasswordService(
      UserRepository users,
      LoginSessionRepository sessions,
      PasswordResetRepository resets,
      LoginAttempts attempts,
      PasswordEncoder passwords,
      AccountEmails emails,
      AuditLog audit,
      TransactionTemplate transaction) {
    this.users = users;
    this.sessions = sessions;
    this.resets = resets;
    this.attempts = attempts;
    this.passwords = passwords;
    this.emails = emails;
    this.audit = audit;
    this.transaction = transaction;
  }

  /** Asks for the current password, so a stolen access token is not enough. */
  public void change(UUID userId, String currentPassword, String newPassword) {
    UserAccount user =
        users.findById(userId).orElseThrow(() -> new NotFoundException("User does not exist."));
    attempts.count(user.getEmail(), user);
    if (!passwords.matches(currentPassword, user.getPasswordHash())) {
      throw new BadCredentialsException("The current password is wrong.");
    }
    String newHash = passwords.encode(newPassword);
    transaction.executeWithoutResult(status -> {
      UserAccount current = users.findAndLock(userId).orElseThrow();
      if (!current.getPasswordHash().equals(user.getPasswordHash())) {
        throw new ConflictException("The password was changed at the same time.");
      }
      replacePassword(current, newHash, "password.changed");
    });
    emails.sendPasswordChanged(user.getEmail());
  }

  /**
   * Sends a reset code, if the account exists.
   *
   * <p>It runs in the background, so the response takes equally long for every email and does not
   * reveal who has an account.
   */
  @Async
  public void requestReset(String email) {
    SecretToken code = transaction.execute(status -> createCode(email));
    if (code != null) {
      emails.sendResetCode(UserAccount.normalize(email), code);
    }
  }

  private SecretToken createCode(String email) {
    UserAccount user =
        users
            .findByEmail(UserAccount.normalize(email))
            .flatMap(found -> users.findAndLock(found.getId()))
            .filter(UserAccount::isActive)
            .orElse(null);
    Instant now = Instant.now();
    if (user == null
        || resets.findById(user.getId()).filter(r -> r.isTooSoonForAnother(now)).isPresent()) {
      return null;
    }
    var code = SecretToken.create(user.getId());
    resets.save(new PasswordReset(code, now));
    audit.record("password.reset-requested", user.getId(), "");
    return code;
  }

  /** Each code works once. */
  public void reset(String code, String newPassword) {
    SecretToken token = SecretToken.parse(code).orElseThrow(PasswordService::invalidCode);
    String newHash = passwords.encode(newPassword);
    String email =
        transaction.execute(status -> {
          UserAccount user =
              users
                  .findAndLock(token.id())
                  .filter(UserAccount::isActive)
                  .orElseThrow(PasswordService::invalidCode);
          resets
              .findById(user.getId())
              .filter(reset -> reset.accepts(token, Instant.now()))
              .orElseThrow(PasswordService::invalidCode);
          replacePassword(user, newHash, "password.reset");
          return user.getEmail();
        });
    emails.sendPasswordChanged(email);
  }

  private void replacePassword(UserAccount user, String newHash, String action) {
    user.changePassword(newHash);
    users.saveAndFlush(user);
    sessions.deleteByUser(user.getId());
    // An older reset code must not work after the password has changed.
    resets.deleteById(user.getId());
    attempts.clear(user.getEmail());
    audit.recordOwnAction(action, user.getId(), "");
  }

  private static BadCredentialsException invalidCode() {
    return new BadCredentialsException("This code is invalid or has expired.");
  }
}
