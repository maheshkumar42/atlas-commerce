package com.atlascommerce.identity.internal.domain;

import java.security.SecureRandom;
import java.util.Base64;
import java.util.Optional;
import java.util.UUID;

/**
 * A value that proves something once: an ID and a random secret.
 *
 * <p>Refresh tokens contain the ID of a login, and password reset codes the ID of a user.
 */
public record SecretToken(UUID id, String secret) {

  private static final SecureRandom RANDOM = new SecureRandom();

  public static SecretToken create(UUID id) {
    byte[] bytes = new byte[32];
    RANDOM.nextBytes(bytes);
    return new SecretToken(id, Base64.getUrlEncoder().withoutPadding().encodeToString(bytes));
  }

  public static Optional<SecretToken> parse(String value) {
    int dot = value.indexOf('.');
    if (dot < 0) {
      return Optional.empty();
    }
    try {
      return Optional.of(
          new SecretToken(UUID.fromString(value.substring(0, dot)), value.substring(dot + 1)));
    } catch (IllegalArgumentException e) {
      return Optional.empty();
    }
  }

  /** A fast hash is safe here, because the secret is random and cannot be guessed. */
  public byte[] hash() {
    return Sha256.hash(secret);
  }

  public String value() {
    return id + "." + secret;
  }

  /** Keeps the secret out of logs. */
  @Override
  public String toString() {
    return "SecretToken[" + id + "]";
  }
}
