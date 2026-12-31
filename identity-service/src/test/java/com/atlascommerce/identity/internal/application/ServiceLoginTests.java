package com.atlascommerce.identity.internal.application;

import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.BadCredentialsException;

class ServiceLoginTests {

  @Test
  void aServiceWithoutASecretCannotSignIn() {
    for (Map<String, String> secrets :
        List.of(Map.<String, String>of(), Map.of("notification-service", ""))) {
      var logins = new ServiceLogin(null, new ServiceLogin.Settings(secrets));

      assertThatExceptionOfType(BadCredentialsException.class)
          .isThrownBy(() -> logins.login("notification-service", "", null));
    }
  }
}
