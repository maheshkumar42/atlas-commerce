package com.atlascommerce;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jose.jwk.source.ImmutableJWKSet;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;

/** Creates access tokens, good and bad ones, with a new key for each test run. */
public final class TestTokens {

  public static final RSAKey KEY = newKey();

  private TestTokens() {}

  public static RSAKey newKey() {
    try {
      return new RSAKeyGenerator(2048).keyIDFromThumbprint(true).generate();
    } catch (JOSEException e) {
      throw new IllegalStateException(e);
    }
  }

  /** The key in the form of the setting JWT_PRIVATE_KEY. */
  public static String privateKey() {
    try {
      return Base64.getEncoder().encodeToString(KEY.toRSAPrivateKey().getEncoded());
    } catch (JOSEException e) {
      throw new IllegalStateException(e);
    }
  }

  public static String create(
      RSAKey key, String issuer, String subject, Duration timeLeft, String... permissions) {
    Instant expiry = Instant.now().plus(timeLeft);
    var claims =
        JwtClaimsSet.builder()
            .issuer(issuer)
            .subject(subject)
            .issuedAt(expiry.minus(Duration.ofMinutes(10)))
            .expiresAt(expiry)
            .claim("permissions", List.of(permissions))
            .build();
    var header = JwsHeader.with(SignatureAlgorithm.RS256).build();
    return new NimbusJwtEncoder(new ImmutableJWKSet<>(new JWKSet(key)))
        .encode(JwtEncoderParameters.from(header, claims))
        .getTokenValue();
  }
}
