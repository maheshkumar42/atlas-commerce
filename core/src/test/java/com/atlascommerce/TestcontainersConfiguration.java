package com.atlascommerce;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.DynamicPropertyRegistrar;

/** Starts what the tests of the core need. */
@TestConfiguration(proxyBeanMethods = false)
@Import(SharedTestConfiguration.class)
public class TestcontainersConfiguration {

  @Bean
  DynamicPropertyRegistrar coreSettings() {
    return properties -> {
      properties.add("atlas.catalog-service.url", FakeCatalogService::url);
      properties.add("atlas.inventory-service.url", FakeInventoryService::url);
      properties.add("atlas.payment-service.url", FakePaymentService::url);
      properties.add("atlas.fulfillment-service.url", FakeFulfillmentService::url);
      properties.add("atlas.security.token-private-key", TestTokens::privateKey);
    };
  }
}
