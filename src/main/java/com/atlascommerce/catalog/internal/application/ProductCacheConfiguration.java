package com.atlascommerce.catalog.internal.application;

import java.time.Duration;
import org.springframework.boot.cache.autoconfigure.RedisCacheManagerBuilderCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.cache.RedisCacheConfiguration;
import org.springframework.data.redis.serializer.JacksonJsonRedisSerializer;
import org.springframework.data.redis.serializer.RedisSerializationContext.SerializationPair;

@Configuration(proxyBeanMethods = false)
class ProductCacheConfiguration {

  /** Increase the number whenever the fields of ProductView change. */
  static final String PRODUCTS = "catalog.product.v1";

  @Bean
  RedisCacheManagerBuilderCustomizer productCache() {
    var configuration =
        RedisCacheConfiguration.defaultCacheConfig()
            .entryTtl(Duration.ofMinutes(5))
            .disableCachingNullValues()
            .serializeValuesWith(
                SerializationPair.fromSerializer(
                    new JacksonJsonRedisSerializer<>(ProductView.class)));
    return builder -> builder.withCacheConfiguration(PRODUCTS, configuration);
  }
}
