package com.atlascommerce.platform;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.cache.concurrent.ConcurrentMapCache;

class ProtectedCacheTests {

  private boolean broken;
  private final AtomicInteger calls = new AtomicInteger();

  private final ConcurrentMapCache redis =
      new ConcurrentMapCache("products") {

        @Override
        protected Object lookup(Object key) {
          use();
          return super.lookup(key);
        }

        @Override
        public void evict(Object key) {
          use();
          super.evict(key);
        }

        private void use() {
          calls.incrementAndGet();
          if (broken) {
            throw new IllegalStateException("Redis does not answer");
          }
        }
      };

  private final ProtectedCache cache =
      new ProtectedCache(
          redis,
          new Protections(
                  new ProtectionSettings(true, Duration.ofSeconds(10), 4, Duration.ofMinutes(1), 1),
                  new SimpleMeterRegistry())
              .breaker("redis"));

  @Test
  void isEmptyWhileRedisDoesNotAnswer() {
    cache.put("key", "value");
    assertThat(cache.get("key").get()).isEqualTo("value");

    breakRedis();
    int before = calls.get();
    assertThat(cache.get("key")).isNull();
    cache.put("other", "value");

    assertThat(calls).hasValue(before);
    assertThat(redis.getNativeCache()).doesNotContainKey("other");
  }

  @Test
  void alwaysTriesToRemoveOldValues() {
    cache.put("key", "old price");
    breakRedis();

    assertThatThrownBy(() -> cache.evict("key")).isInstanceOf(IllegalStateException.class);
    broken = false;
    cache.evict("key");

    assertThat(redis.getNativeCache()).isEmpty();
  }

  private void breakRedis() {
    broken = true;
    for (int i = 0; i < 4; i++) {
      catchThrowable(() -> cache.get("key"));
    }
  }
}
