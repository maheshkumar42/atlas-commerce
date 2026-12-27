package com.atlascommerce;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.modulith.core.ApplicationModules;

class ModularityTests {

  private final ApplicationModules modules = ApplicationModules.of(AtlasCommerceApplication.class);

  @Test
  void allModulesAreDetected() {
    assertThat(modules.stream().map(module -> module.getIdentifier().toString()))
        .containsExactlyInAnyOrder(
            "identity",
            "catalog",
            "inventory",
            "cart",
            "orders",
            "payments",
            "fulfillment",
            "notifications",
            "reporting",
            "platform");
  }

  @Test
  void moduleBoundariesAreRespected() {
    modules.verify();
  }
}
