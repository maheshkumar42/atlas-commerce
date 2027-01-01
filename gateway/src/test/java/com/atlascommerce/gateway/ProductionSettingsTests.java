package com.atlascommerce.gateway;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.annotation.Configuration;

/** Starts nothing but an empty application with the real settings of the gateway. */
class ProductionSettingsTests {

  private static final List<String> COMPLETE =
      List.of(
          "--REDIS_HOST=redis",
          "--CORE_URL=http://core",
          "--NOTIFICATION_SERVICE_URL=http://notification",
          "--PAYMENT_SERVICE_URL=http://payment",
          "--FULFILLMENT_SERVICE_URL=http://fulfillment",
          "--CATALOG_SERVICE_URL=http://catalog",
          "--INVENTORY_SERVICE_URL=http://inventory",
          "--IDENTITY_SERVICE_URL=http://identity");

  @Test
  void startsWithAllSettings() {
    start("prod", COMPLETE);
  }

  @Test
  void namesEverySettingThatStillMeansThisComputer() {
    var settings = new ArrayList<>(COMPLETE);
    settings.removeIf(
        setting -> setting.startsWith("--CORE_URL=") || setting.startsWith("--REDIS_HOST="));

    assertThatThrownBy(() -> start("prod", settings))
        .hasMessage("These settings are missing in production: CORE_URL, REDIS_HOST");
  }

  @Test
  void developersNeedNoSettings() {
    start("default", List.of());
  }

  private static void start(String profile, List<String> settings) {
    try (var context =
        new SpringApplicationBuilder(Empty.class)
            .web(WebApplicationType.NONE)
            .profiles(profile)
            .run(settings.toArray(String[]::new))) {
      assertThat(context.isRunning()).isTrue();
    }
  }

  @Configuration(proxyBeanMethods = false)
  static class Empty {}
}
