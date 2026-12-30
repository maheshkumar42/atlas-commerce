package com.atlascommerce.platform;

import org.slf4j.MDC;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.task.TaskDecorator;
import org.springframework.scheduling.annotation.EnableAsync;

/** Lets slow work, such as sending email, continue after the response is sent. */
@Configuration(proxyBeanMethods = false)
@EnableAsync
class AsyncConfiguration {

  /** Keeps the correlation ID of the request in the logs of its background work. */
  @Bean
  TaskDecorator keepCorrelationId() {
    return task -> {
      String correlationId = MDC.get(CorrelationIdFilter.MDC_KEY);
      return () -> {
        try (var ignored = MDC.putCloseable(CorrelationIdFilter.MDC_KEY, correlationId)) {
          task.run();
        }
      };
    };
  }
}
