package com.atlascommerce.identity.internal.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import org.hibernate.annotations.UuidGenerator;

/** One login on one device. Only its newest refresh token is valid. */
@Entity
@Table(schema = "identity", name = "login_session")
public class LoginSession {

  private static final Duration TIME_LIMIT = Duration.ofDays(30);

  @Id
  @UuidGenerator(style = UuidGenerator.Style.VERSION_7)
  private UUID id;

  @Column(nullable = false, updatable = false)
  private UUID userId;

  @Column(nullable = false)
  private byte[] tokenHash = new byte[0];

  @Column(nullable = false, updatable = false)
  private Instant expiresAt;

  /** Required by JPA. */
  protected LoginSession() {}

  public LoginSession(UUID userId, Instant now) {
    this.userId = userId;
    this.expiresAt = now.plus(TIME_LIMIT);
  }

  /** Creates a new refresh token, which makes the previous one invalid. */
  public RefreshToken replaceToken() {
    var token = RefreshToken.create(id);
    this.tokenHash = token.hash();
    return token;
  }

  public boolean isCurrent(RefreshToken token) {
    return MessageDigest.isEqual(tokenHash, token.hash());
  }

  public boolean isExpired(Instant now) {
    return !now.isBefore(expiresAt);
  }

  public UUID getUserId() {
    return userId;
  }
}
