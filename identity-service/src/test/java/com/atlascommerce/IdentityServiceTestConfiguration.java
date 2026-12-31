package com.atlascommerce;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.DynamicPropertyRegistrar;

/** Starts what the tests of this service need. The core is not one of them. */
@TestConfiguration(proxyBeanMethods = false)
@Import(SharedTestConfiguration.class)
public class IdentityServiceTestConfiguration {

  @Bean
  DynamicPropertyRegistrar serviceSettings() {
    return properties -> properties.add("atlas.security.token-private-key", TestTokens::privateKey);
  }
}
