package com.atlascommerce.identity.internal.domain;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.Optional;
import java.util.UUID;

/** The value a client uses to get a new access token: the login's ID and a random secret. */
public record RefreshToken(UUID sessionId, String secret) {

  private static final SecureRandom RANDOM = new SecureRandom();

  public static RefreshToken create(UUID sessionId) {
    byte[] bytes = new byte[32];
    RANDOM.nextBytes(bytes);
    return new RefreshToken(
        sessionId, Base64.getUrlEncoder().withoutPadding().encodeToString(bytes));
  }

  public static Optional<RefreshToken> parse(String value) {
    int dot = value.indexOf('.');
    if (dot < 0) {
      return Optional.empty();
    }
    try {
      return Optional.of(
          new RefreshToken(UUID.fromString(value.substring(0, dot)), value.substring(dot + 1)));
    } catch (IllegalArgumentException e) {
      return Optional.empty();
    }
  }

  /** A fast hash is safe here, because the secret is random and cannot be guessed. */
  public byte[] hash() {
    try {
      return MessageDigest.getInstance("SHA-256").digest(secret.getBytes(StandardCharsets.UTF_8));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }

  public String value() {
    return sessionId + "." + secret;
  }

  /** Keeps the secret out of logs. */
  @Override
  public String toString() {
    return "RefreshToken[" + sessionId + "]";
  }
}
