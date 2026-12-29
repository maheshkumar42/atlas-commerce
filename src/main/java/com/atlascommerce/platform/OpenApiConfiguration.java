package com.atlascommerce.platform;

import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Describes the generated API documentation. */
@Configuration(proxyBeanMethods = false)
class OpenApiConfiguration {

  @Bean
  OpenAPI atlasOpenApi() {
    return new OpenAPI().info(new Info().title("Atlas Commerce API").version("v1"));
  }
}
