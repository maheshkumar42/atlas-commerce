package com.atlascommerce.identity.internal.application;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.interfaces.RSAPrivateCrtKey;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.RSAPublicKeySpec;
import java.util.Base64;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** The key that signs access tokens. Everyone may know its public half, which only checks them. */
@Component
public class TokenKey {

  private final RSAKey key;

  TokenKey(@Value("${atlas.security.token-private-key}") String privateKey) {
    this.key = read(privateKey);
  }

  /** For other services, in the standard JWK format. */
  public Map<String, Object> publicKeys() {
    return new JWKSet(key).toJSONObject(true);
  }

  RSAKey privateKey() {
    return key;
  }

  private static RSAKey read(String privateKey) {
    try {
      var factory = KeyFactory.getInstance("RSA");
      var bytes = Base64.getDecoder().decode(privateKey);
      var secret = (RSAPrivateCrtKey) factory.generatePrivate(new PKCS8EncodedKeySpec(bytes));
      var open =
          factory.generatePublic(
              new RSAPublicKeySpec(secret.getModulus(), secret.getPublicExponent()));
      return new RSAKey.Builder((RSAPublicKey) open)
          .privateKey(secret)
          .keyIDFromThumbprint()
          .build();
    } catch (GeneralSecurityException | IllegalArgumentException | JOSEException e) {
      // Without the cause, because its message could contain a part of the key.
      throw new IllegalStateException("JWT_PRIVATE_KEY is not a valid key. See .env.example.");
    }
  }
}
