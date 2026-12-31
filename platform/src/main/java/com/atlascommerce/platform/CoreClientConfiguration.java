package com.atlascommerce.platform;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.ClientHttpRequestInterceptor;
import org.springframework.web.client.RestClient;

/** Lets a service call the internal API of the core and of other services. */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty("atlas.core.url")
@EnableConfigurationProperties(CoreSettings.class)
class CoreClientConfiguration {

  /** Signs in at the core. Its tokens also work at the other services. */
  @Bean
  ClientHttpRequestInterceptor serviceSignIn(CoreSettings settings) {
    return new ServiceSignIn(
        ServiceClients.builder(settings.url(), settings.timeout()).build(), settings);
  }

  @Bean
  RestClient coreClient(CoreSettings settings, ClientHttpRequestInterceptor serviceSignIn) {
    return ServiceClients.builder(settings.url(), settings.timeout())
        .requestInterceptor(serviceSignIn)
        .build();
  }
}
