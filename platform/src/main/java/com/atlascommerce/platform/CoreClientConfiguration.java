package com.atlascommerce.platform;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.client.RestClient;

/** Lets other services call the internal API of the core. */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty("atlas.core.url")
@EnableConfigurationProperties(CoreSettings.class)
class CoreClientConfiguration {

  /** Signs in by itself. */
  @Bean
  RestClient coreClient(CoreSettings settings) {
    var plain = ServiceClients.builder(settings.url(), settings.timeout()).build();
    return plain.mutate().requestInterceptor(new ServiceSignIn(plain, settings)).build();
  }
}
