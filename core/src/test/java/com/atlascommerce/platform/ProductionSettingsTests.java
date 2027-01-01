package com.atlascommerce.platform;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.annotation.Configuration;

/** Starts nothing but an empty application with the real settings of the core. */
class ProductionSettingsTests {

  private static final List<String> COMPLETE =
      List.of(
          "--DB_URL=jdbc:postgresql://db/atlas",
          "--DB_USERNAME=atlas",
          "--DB_PASSWORD=secret",
          "--CORE_SERVICE_SECRET=secret",
          "--KAFKA_SERVERS=kafka:9092",
          "--IDENTITY_SERVICE_URL=http://identity",
          "--CATALOG_SERVICE_URL=http://catalog",
          "--INVENTORY_SERVICE_URL=http://inventory",
          "--PAYMENT_SERVICE_URL=http://payment",
          "--FULFILLMENT_SERVICE_URL=http://fulfillment");

  @Test
  void startsWithAllSettings() {
    start("prod", COMPLETE);
  }

  @Test
  void namesEverySettingThatStillMeansThisComputer() {
    var settings = new ArrayList<>(COMPLETE);
    settings.removeIf(
        setting -> setting.startsWith("--DB_URL=") || setting.startsWith("--KAFKA_SERVERS="));

    assertThatThrownBy(() -> start("prod", settings))
        .hasMessage("These settings are missing in production: DB_URL, KAFKA_SERVERS");
  }

  @Test
  void aSecretMustNotBeEmpty() {
    var settings = new ArrayList<>(COMPLETE);
    settings.remove("--DB_PASSWORD=secret");
    settings.add("--DB_PASSWORD=");

    assertThatThrownBy(() -> start("prod", settings))
        .hasMessage("These settings are missing in production: DB_PASSWORD");
  }

  @Test
  void aSettingMustNotBeUnknown() {
    var settings = new ArrayList<>(COMPLETE);
    settings.remove("--DB_PASSWORD=secret");
    // Like a missing variable. We cannot leave it out, because your .env could have it.
    settings.add("--DB_PASSWORD=${DOES_NOT_EXIST}");

    assertThatThrownBy(() -> start("prod", settings))
        .hasMessage("These settings are missing in production: DB_PASSWORD");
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
