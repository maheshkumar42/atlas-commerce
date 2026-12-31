package com.atlascommerce;

import com.atlascommerce.platform.ProtectionSettings;
import com.atlascommerce.platform.Protections;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;

/** For tests that create a client without Spring. */
public final class TestProtections {

  public static final Protections OFF =
      new Protections(
          new ProtectionSettings(false, Duration.ofSeconds(10), 10, Duration.ofSeconds(10), 40),
          new SimpleMeterRegistry());

  private TestProtections() {}
}
