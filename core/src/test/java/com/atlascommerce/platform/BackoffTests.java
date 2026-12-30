package com.atlascommerce.platform;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class BackoffTests {

  @ParameterizedTest
  @CsvSource({"PT0S, PT1M", "PT2M, PT1M", "PT30M, PT15M", "PT2H, PT1H", "P3D, PT1H"})
  void waitsHalfAsLongAsTheWorkIsStuck(Duration stuckFor, Duration wait) {
    Instant now = Instant.parse("2026-06-01T12:00:00Z");

    assertThat(Backoff.nextAttempt(now.minus(stuckFor), now)).isEqualTo(now.plus(wait));
  }
}
