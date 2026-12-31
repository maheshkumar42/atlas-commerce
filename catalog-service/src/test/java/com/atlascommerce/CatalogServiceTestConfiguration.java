package com.atlascommerce;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.DynamicPropertyRegistrar;
import org.testcontainers.containers.GenericContainer;

/** Starts what the tests of this service need. The core is not one of them. */
@TestConfiguration(proxyBeanMethods = false)
@Import(SharedTestConfiguration.class)
public class CatalogServiceTestConfiguration {

  @Bean
  @ServiceConnection(name = "redis")
  GenericContainer<?> redisContainer() {
    return new GenericContainer<>("redis:8").withExposedPorts(6379);
  }

  @Bean
  DynamicPropertyRegistrar serviceSettings() {
    return properties -> properties.add("atlas.security.key-url", PublicKeyServer::url);
  }
}
