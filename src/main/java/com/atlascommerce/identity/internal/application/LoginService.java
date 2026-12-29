package com.atlascommerce.identity.internal.application;

import com.atlascommerce.identity.internal.domain.LoginSession;
import com.atlascommerce.identity.internal.domain.RefreshToken;
import com.atlascommerce.identity.internal.domain.UserAccount;
import com.atlascommerce.identity.internal.persistence.LoginSessionRepository;
import com.atlascommerce.identity.internal.persistence.UserRepository;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class LoginService {

  private static final Logger log = LoggerFactory.getLogger(LoginService.class);

  private final UserRepository users;
  private final LoginSessionRepository sessions;
  private final PasswordEncoder passwords;
  private final AccessTokens accessTokens;
  private final TransactionTemplate transaction;
  private final String unknownUserHash;

  LoginService(
      UserRepository users,
      LoginSessionRepository sessions,
      PasswordEncoder passwords,
      AccessTokens accessTokens,
      TransactionTemplate transaction) {
    this.users = users;
    this.sessions = sessions;
    this.passwords = passwords;
    this.accessTokens = accessTokens;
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
    Optional<UserAccount> user = users.findByEmail(UserAccount.normalize(email));
    String hash = user.map(UserAccount::getPasswordHash).orElse(unknownUserHash);
    boolean correct = passwords.matches(password, hash);
    if (!correct || user.isEmpty() || !user.get().isActive()) {
      throw new BadCredentialsException("The email or password is wrong.");
    }
    return transaction.execute(status ->
        issue(user.get(), sessions.save(new LoginSession(user.get().getId(), Instant.now()))));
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
    RefreshToken token = RefreshToken.parse(refreshToken).orElse(null);
    if (token == null) {
      return Optional.empty();
    }
    LoginSession session = sessions.findAndLock(token.sessionId()).orElse(null);
    if (session == null) {
      return Optional.empty();
    }
    if (!session.isCurrent(token)) {
      log.warn("An old refresh token was used. Ended login {}", token.sessionId());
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
    RefreshToken.parse(refreshToken)
        .flatMap(token -> sessions.findAndLock(token.sessionId()).filter(s -> s.isCurrent(token)))
        .ifPresent(sessions::delete);
  }

  @Scheduled(initialDelay = 1, fixedDelay = 60, timeUnit = TimeUnit.MINUTES)
  @Transactional
  public void deleteExpiredSessions() {
    sessions.deleteExpired(Instant.now());
  }

  private Tokens issue(UserAccount user, LoginSession session) {
    return new Tokens(
        accessTokens.create(user),
        AccessTokens.TIME_LIMIT.toSeconds(),
        session.replaceToken().value());
  }
}
