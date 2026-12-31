package com.atlascommerce.identity.internal.application;

import com.atlascommerce.identity.internal.domain.LoginSession;
import com.atlascommerce.identity.internal.domain.SecretToken;
import com.atlascommerce.identity.internal.domain.UserAccount;
import com.atlascommerce.identity.internal.persistence.LoginSessionRepository;
import com.atlascommerce.identity.internal.persistence.UserRepository;
import com.atlascommerce.platform.AuditLog;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class LoginService {

  private final UserRepository users;
  private final LoginSessionRepository sessions;
  private final LoginAttempts attempts;
  private final PasswordEncoder passwords;
  private final AccessTokens accessTokens;
  private final AuditLog audit;
  private final TransactionTemplate transaction;
  private final String unknownUserHash;

  LoginService(
      UserRepository users,
      LoginSessionRepository sessions,
      LoginAttempts attempts,
      PasswordEncoder passwords,
      AccessTokens accessTokens,
      AuditLog audit,
      TransactionTemplate transaction) {
    this.users = users;
    this.sessions = sessions;
    this.attempts = attempts;
    this.passwords = passwords;
    this.accessTokens = accessTokens;
    this.audit = audit;
    this.transaction = transaction;
    this.unknownUserHash = passwords.encode(UUID.randomUUID().toString());
  }

  /**
   * Checks the password and starts a login session.
   *
   * <p>Unknown emails also go through a password check. Otherwise, a faster answer would reveal
   * which emails have an account. The slow check runs outside a transaction, so it does not hold a
   * database connection.
   */
  public Tokens login(String email, String password) {
    UserAccount user = users.findByEmail(UserAccount.normalize(email)).orElse(null);
    attempts.count(email, user);
    String hash = user == null ? unknownUserHash : user.getPasswordHash();
    if (!passwords.matches(password, hash) || user == null) {
      throw wrongCredentials();
    }
    return transaction.execute(status -> startSession(user));
  }

  /** The account may have changed during the slow password check, so it is read again. */
  private Tokens startSession(UserAccount checked) {
    UserAccount user =
        users
            .findAndLock(checked.getId())
            .filter(UserAccount::isActive)
            .filter(current -> current.getPasswordHash().equals(checked.getPasswordHash()))
            .orElseThrow(LoginService::wrongCredentials);
    attempts.clear(user.getEmail());
    audit.recordOwnAction("login.succeeded", user.getId(), "");
    return issue(user, sessions.save(new LoginSession(user.getId(), Instant.now())));
  }

  private static BadCredentialsException wrongCredentials() {
    return new BadCredentialsException("The email or password is wrong.");
  }

  /**
   * Exchanges a refresh token for new tokens. Each refresh token works once.
   *
   * <p>If an old one is used again, somebody probably stole it. We cannot tell the thief from the
   * owner, so the login ends for both. The caller must reject the request when the result is empty;
   * throwing here would undo that.
   */
  @Transactional
  public Optional<Tokens> refresh(String refreshToken) {
    SecretToken token = SecretToken.parse(refreshToken).orElse(null);
    if (token == null) {
      return Optional.empty();
    }
    LoginSession session = sessions.findAndLock(token.id()).orElse(null);
    if (session == null) {
      return Optional.empty();
    }
    if (!session.isCurrent(token)) {
      audit.record("login.stolen-token-suspected", session.getUserId(), "Login " + token.id());
      sessions.delete(session);
      return Optional.empty();
    }
    Optional<UserAccount> user = users.findById(session.getUserId()).filter(UserAccount::isActive);
    if (session.isExpired(Instant.now()) || user.isEmpty()) {
      sessions.delete(session);
      return Optional.empty();
    }
    return Optional.of(issue(user.get(), session));
  }

  @Transactional
  public void logout(String refreshToken) {
    SecretToken.parse(refreshToken)
        .flatMap(token -> sessions.findAndLock(token.id()).filter(s -> s.isCurrent(token)))
        .ifPresent(sessions::delete);
  }

  private Tokens issue(UserAccount user, LoginSession session) {
    return new Tokens(
        accessTokens.create(user),
        AccessTokens.TIME_LIMIT.toSeconds(),
        session.replaceToken().value());
  }
}
