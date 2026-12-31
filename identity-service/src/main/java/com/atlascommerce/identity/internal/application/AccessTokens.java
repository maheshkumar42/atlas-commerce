package com.atlascommerce.identity.internal.application;

import com.atlascommerce.identity.internal.domain.UserAccount;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.source.ImmutableJWKSet;
import java.time.Duration;
import java.time.Instant;
import java.util.Set;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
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

  AccessTokens(TokenKey key) {
    this.encoder = new NimbusJwtEncoder(new ImmutableJWKSet<>(new JWKSet(key.privateKey())));
  }

  /** The token holds only an ID and permissions, because anyone who has it can read it. */
  String create(UserAccount user) {
    return create(user.getId().toString(), user.permissions());
  }

  String create(String subject, Set<String> permissions) {
    Instant now = Instant.now();
    var claims =
        JwtClaimsSet.builder()
            .issuer("atlas-commerce")
            .subject(subject)
            .issuedAt(now)
            .expiresAt(now.plus(TIME_LIMIT))
            .claim("permissions", permissions)
            .build();
    var header = JwsHeader.with(SignatureAlgorithm.RS256).build();
    return encoder.encode(JwtEncoderParameters.from(header, claims)).getTokenValue();
  }
}
