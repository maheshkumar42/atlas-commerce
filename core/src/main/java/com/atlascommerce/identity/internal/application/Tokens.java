package com.atlascommerce.identity.internal.application;

/** What a client receives after signing in. */
public record Tokens(String accessToken, long expiresInSeconds, String refreshToken) {

  /** Keeps the tokens out of logs. */
  @Override
  public String toString() {
    return "Tokens[hidden]";
  }
}
