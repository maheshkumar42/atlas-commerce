package com.atlascommerce.platform;

import java.time.InstantSource;
import java.util.Set;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Only for services that call others. */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty("atlas.identity-service.service")
@EnableConfigurationProperties(IdentitySettings.class)
class ServiceTokensConfiguration {

  @Bean
  ServiceTokens serviceTokens(IdentitySettings settings, ServiceClients clients) {
    var identity = clients.builder("identity-service", settings.url(), settings.timeout()).build();
    return permissions ->
        new ServiceSignIn(identity, settings, Set.of(permissions), InstantSource.system());
  }
}
