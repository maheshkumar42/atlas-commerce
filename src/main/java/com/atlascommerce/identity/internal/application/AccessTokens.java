package com.atlascommerce.identity.internal.application;

import com.atlascommerce.identity.internal.domain.UserAccount;
import java.time.Duration;
import java.time.Instant;
import javax.crypto.SecretKey;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;
import org.springframework.stereotype.Component;

/** Creates signed access tokens. They are short-lived, because they cannot be taken back. */
@Component
class AccessTokens {

  static final Duration TIME_LIMIT = Duration.ofMinutes(10);

  private final JwtEncoder encoder;

  AccessTokens(SecretKey tokenKey) {
    this.encoder = NimbusJwtEncoder.withSecretKey(tokenKey).build();
  }

  /** The token holds only an ID and permissions, because anyone who has it can read it. */
  String create(UserAccount user) {
    Instant now = Instant.now();
    var claims =
        JwtClaimsSet.builder()
            .issuer("atlas-commerce")
            .subject(user.getId().toString())
            .issuedAt(now)
            .expiresAt(now.plus(TIME_LIMIT))
            .claim("permissions", user.permissions())
            .build();
    var header = JwsHeader.with(MacAlgorithm.HS256).build();
    return encoder.encode(JwtEncoderParameters.from(header, claims)).getTokenValue();
  }
}
