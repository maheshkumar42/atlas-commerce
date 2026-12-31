package com.atlascommerce.platform;

import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import java.util.concurrent.Callable;
import java.util.function.Supplier;
import org.springframework.cache.Cache;

/**
 * While Redis does not answer, this cache is empty and forgets everything. So requests go to the
 * database at once, instead of waiting for Redis first.
 */
class ProtectedCache implements Cache {

  private final Cache cache;
  private final CircuitBreaker breaker;

  ProtectedCache(Cache cache, CircuitBreaker breaker) {
    this.cache = cache;
    this.breaker = breaker;
  }

  @Override
  public String getName() {
    return cache.getName();
  }

  @Override
  public Object getNativeCache() {
    return cache.getNativeCache();
  }

  @Override
  public ValueWrapper get(Object key) {
    return ask(() -> cache.get(key));
  }

  @Override
  public <T> T get(Object key, Class<T> type) {
    return ask(() -> cache.get(key, type));
  }

  /** Nothing uses this. It mixes the errors of Redis with those of the loader. */
  @Override
  public <T> T get(Object key, Callable<T> loader) {
    throw new UnsupportedOperationException("Use @Cacheable without \"sync\"");
  }

  @Override
  public void put(Object key, Object value) {
    ask(() -> {
      cache.put(key, value);
      return null;
    });
  }

  /** Always tries. If we left it out, customers could see an old price when Redis is back. */
  @Override
  public void evict(Object key) {
    cache.evict(key);
  }

  /** Always tries, like {@link #evict}. */
  @Override
  public void clear() {
    cache.clear();
  }

  private <T> T ask(Supplier<T> request) {
    return breaker.tryAcquirePermission() ? measured(request) : null;
  }

  private <T> T measured(Supplier<T> request) {
    long start = breaker.getCurrentTimestamp();
    try {
      T answer = request.get();
      breaker.onSuccess(breaker.getCurrentTimestamp() - start, breaker.getTimestampUnit());
      return answer;
    } catch (RuntimeException e) {
      breaker.onError(breaker.getCurrentTimestamp() - start, breaker.getTimestampUnit(), e);
      throw e;
    }
  }
}
