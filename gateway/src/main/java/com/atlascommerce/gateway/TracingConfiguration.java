package com.atlascommerce.gateway;

import io.micrometer.observation.ObservationPredicate;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.server.observation.ServerRequestObservationContext;

/** Decides what does not belong in a trace. The rest is in application.yaml. */
@Configuration(proxyBeanMethods = false)
class TracingConfiguration {

  /** Docker asks every 5 seconds whether we are healthy. */
  @Bean
  ObservationPredicate noHealthChecks() {
    return (name, context) ->
        !(context instanceof ServerRequestObservationContext request
            && request.getCarrier().getRequestURI().startsWith("/actuator"));
  }
}
