package com.atlascommerce.platform;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.data.redis.autoconfigure.LettuceClientOptionsBuilderCustomizer;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.web.servlet.HandlerExceptionResolver;

/** Limits requests, in services that set a limit. */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty("atlas.rate-limit.requests-per-minute")
class RateLimitConfiguration {

  /** Runs before the token check, so requests with invalid tokens are counted too. */
  @Bean
  FilterRegistrationBean<RateLimitFilter> rateLimitFilter(
      StringRedisTemplate redis,
      @Qualifier("handlerExceptionResolver") HandlerExceptionResolver errors,
      @Value("${atlas.rate-limit.requests-per-minute}") int requestsPerMinute,
      @Value("${atlas.rate-limit.auth-requests-per-minute}") int authRequestsPerMinute) {
    var registration =
        new FilterRegistrationBean<>(
            new RateLimitFilter(redis, errors, requestsPerMinute, authRequestsPerMinute));
    registration.setOrder(Ordered.HIGHEST_PRECEDENCE + 1);
    return registration;
  }

  /** While Redis is down, fail at once. Otherwise, every request would wait for the timeout. */
  @Bean
  LettuceClientOptionsBuilderCustomizer failFastWithoutRedis() {
    return options ->
        options.disconnectedBehavior(
            io.lettuce.core.ClientOptions.DisconnectedBehavior.REJECT_COMMANDS);
  }
}
