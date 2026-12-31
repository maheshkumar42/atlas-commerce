package com.atlascommerce.platform;

import org.slf4j.MDC;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.task.TaskDecorator;
import org.springframework.core.task.support.ContextPropagatingTaskDecorator;
import org.springframework.scheduling.annotation.EnableAsync;

/** Lets slow work, such as sending email, continue after the response is sent. */
@Configuration(proxyBeanMethods = false)
@EnableAsync
class AsyncConfiguration {

  /** Keeps the correlation ID and the trace of the request in its background work. */
  @Bean
  TaskDecorator keepContext() {
    var trace = new ContextPropagatingTaskDecorator();
    return task -> {
      String correlationId = MDC.get(CorrelationIdFilter.MDC_KEY);
      var traced = trace.decorate(task);
      return () -> {
        try (var ignored = MDC.putCloseable(CorrelationIdFilter.MDC_KEY, correlationId)) {
          traced.run();
        }
      };
    };
  }
}
