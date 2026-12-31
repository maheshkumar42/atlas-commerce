package com.atlascommerce;

import java.io.IOException;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.DynamicPropertyRegistrar;

/** Starts what the tests of this service need. The other services are not among them. */
@TestConfiguration(proxyBeanMethods = false)
@Import(SharedTestConfiguration.class)
public class ServiceTestConfiguration {

  @Bean
  FakeServices fakeServices() throws IOException {
    return new FakeServices();
  }

  @Bean
  DynamicPropertyRegistrar serviceSettings(FakeServices services) {
    return properties -> {
      properties.add("atlas.identity-service.url", services::url);
      properties.add("atlas.fulfillment-service.url", services::fulfillmentUrl);
      properties.add("atlas.identity-service.secret", () -> "test-only-secret");
    };
  }
}
