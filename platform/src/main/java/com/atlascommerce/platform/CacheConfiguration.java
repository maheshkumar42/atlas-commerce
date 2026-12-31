package com.atlascommerce.platform;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.cache.autoconfigure.RedisCacheManagerBuilderCustomizer;
import org.springframework.boot.data.redis.autoconfigure.LettuceClientOptionsBuilderCustomizer;
import org.springframework.cache.CacheManager;
import org.springframework.cache.annotation.CachingConfigurer;
import org.springframework.cache.annotation.EnableCaching;
import org.springframework.cache.interceptor.CacheErrorHandler;
import org.springframework.cache.interceptor.CacheResolver;
import org.springframework.cache.interceptor.LoggingCacheErrorHandler;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.cache.RedisCacheWriter;
import org.springframework.data.redis.cache.RedisCacheWriter.RedisCacheWriterConfigurer;
import org.springframework.data.redis.connection.RedisConnectionFactory;

/**
 * Turns on caching, in services that use it.
 *
 * <p>The low order number puts caching around transactions, so a cached value is removed only after
 * the database change is committed.
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "spring.cache.type", havingValue = "redis")
@EnableCaching(order = 0)
class CacheConfiguration implements CachingConfigurer {

  private final ObjectProvider<CacheManager> caches;
  private final ObjectProvider<Protections> protections;

  /** The caches start very early, so this asks for the others only when it needs them. */
  CacheConfiguration(ObjectProvider<CacheManager> caches, ObjectProvider<Protections> protections) {
    this.caches = caches;
    this.protections = protections;
  }

  @Override
  public CacheResolver cacheResolver() {
    return operation -> {
      var breaker = protections.getObject().breaker("redis");
      return operation.getOperation().getCacheNames().stream()
          .map(name -> new ProtectedCache(caches.getObject().getCache(name), breaker))
          .toList();
    };
  }

  /**
   * By default, Spring updates Redis in the background, so a reader could still see an old value
   * just after a change. Immediate writes wait until Redis has been updated.
   */
  @Bean
  RedisCacheManagerBuilderCustomizer immediateCacheWrites(RedisConnectionFactory redis) {
    var writer = RedisCacheWriter.create(redis, RedisCacheWriterConfigurer::immediateWrites);
    return builder -> builder.cacheWriter(writer);
  }

  /** While Redis is down, fail at once. Otherwise, every request would wait for the timeout. */
  @Bean
  LettuceClientOptionsBuilderCustomizer failFastWithoutRedis() {
    return options ->
        options.disconnectedBehavior(
            io.lettuce.core.ClientOptions.DisconnectedBehavior.REJECT_COMMANDS);
  }

  /** If Redis fails, log a warning and carry on with PostgreSQL. */
  @Override
  public CacheErrorHandler errorHandler() {
    return new LoggingCacheErrorHandler();
  }
}
