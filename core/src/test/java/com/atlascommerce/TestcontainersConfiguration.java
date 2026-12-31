package com.atlascommerce;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.DynamicPropertyRegistrar;
import org.testcontainers.containers.GenericContainer;

/** Starts what the tests of the core need. */
@TestConfiguration(proxyBeanMethods = false)
@Import(SharedTestConfiguration.class)
public class TestcontainersConfiguration {

  @Bean
  @ServiceConnection(name = "redis")
  GenericContainer<?> redisContainer() {
    return new GenericContainer<>("redis:8").withExposedPorts(6379);
  }

  @Bean
  DynamicPropertyRegistrar coreSettings() {
    return properties -> {
      properties.add("atlas.payment-service.url", FakePaymentService::url);
      properties.add("atlas.fulfillment-service.url", FakeFulfillmentService::url);
      properties.add("atlas.security.token-private-key", TestTokens::privateKey);
    };
  }
}
