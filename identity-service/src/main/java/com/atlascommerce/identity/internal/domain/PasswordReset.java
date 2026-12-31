package com.atlascommerce.identity.internal.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

/** The newest password reset code of one user. */
@Entity
@Table(schema = "identity", name = "password_reset")
public class PasswordReset {

  public static final Duration TIME_LIMIT = Duration.ofMinutes(30);
  private static final Duration PAUSE = Duration.ofMinutes(2);

  @Id private UUID userId;

  @Column(nullable = false)
  private byte[] tokenHash;

  @Column(nullable = false)
  private Instant createdAt;

  @Column(nullable = false)
  private Instant expiresAt;

  /** Required by JPA. */
  protected PasswordReset() {}

  public PasswordReset(SecretToken token, Instant now) {
    this.userId = token.id();
    this.tokenHash = token.hash();
    this.createdAt = now;
    this.expiresAt = now.plus(TIME_LIMIT);
  }

  /** Prevents someone from filling another person's inbox. */
  public boolean isTooSoonForAnother(Instant now) {
    return now.isBefore(createdAt.plus(PAUSE));
  }

  public boolean accepts(SecretToken token, Instant now) {
    return now.isBefore(expiresAt) && MessageDigest.isEqual(tokenHash, token.hash());
  }
}
