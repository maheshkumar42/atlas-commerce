package com.atlascommerce;

import java.io.IOException;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.DynamicPropertyRegistrar;

/** Starts what the tests of this service need. The core itself is not one of them. */
@TestConfiguration(proxyBeanMethods = false)
@Import(SharedTestConfiguration.class)
public class ServiceTestConfiguration {

  @Bean
  FakeCore fakeCore() throws IOException {
    return new FakeCore();
  }

  @Bean
  DynamicPropertyRegistrar serviceSettings(FakeCore core) {
    return properties -> {
      properties.add("atlas.core.url", core::url);
      properties.add("atlas.fulfillment-service.url", core::fulfillmentUrl);
      properties.add("atlas.core.secret", () -> "test-only-secret");
    };
  }
}
