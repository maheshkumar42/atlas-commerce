package com.atlascommerce.identity.internal.application;

import com.atlascommerce.identity.internal.domain.Role;
import com.atlascommerce.identity.internal.domain.UserAccount;
import com.atlascommerce.identity.internal.persistence.UserRepository;
import com.nimbusds.jose.JOSEException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.crypto.factory.PasswordEncoderFactories;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;

@Configuration(proxyBeanMethods = false)
class IdentityConfiguration {

  /** Uses bcrypt, and stores its name with each hash so we can change it later. */
  @Bean
  PasswordEncoder passwordEncoder() {
    return PasswordEncoderFactories.createDelegatingPasswordEncoder();
  }

  @Bean
  JwtDecoder tokenDecoder(TokenKey key) throws JOSEException {
    var decoder =
        NimbusJwtDecoder.withPublicKey(key.privateKey().toRSAPublicKey())
            .signatureAlgorithm(SignatureAlgorithm.RS256)
            .build();
    decoder.setJwtValidator(JwtValidators.createDefaultWithIssuer("atlas-commerce"));
    return decoder;
  }

  /** Creates the first administrator, because only an administrator can appoint others. */
  @Bean
  ApplicationRunner firstAdministrator(
      UserService service,
      UserRepository users,
      @Value("${atlas.security.admin-email}") String email,
      @Value("${atlas.security.admin-password}") String password) {
    return arguments -> {
      if (!email.isBlank()
          && !password.isBlank()
          && users.findByEmail(UserAccount.normalize(email)).isEmpty()) {
        service.create(email, password, Role.SYSTEM_ADMIN);
      }
    };
  }
}
