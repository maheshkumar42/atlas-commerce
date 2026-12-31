package com.atlascommerce.platform;

import io.micrometer.core.instrument.Tags;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.boot.health.contributor.Status;
import org.springframework.boot.health.registry.HealthContributorRegistry;
import org.springframework.boot.health.registry.ReactiveHealthContributorRegistry;
import org.springframework.stereotype.Component;

/** Shows which of the systems that a service needs are down, as this service sees it. */
@Component
class DependencyMonitor implements Measured {

  private static final Set<String> DEPENDENCIES = Set.of("db", "kafka", "redis", "mail");

  private final HealthContributorRegistry health;
  private final ObjectProvider<ReactiveHealthContributorRegistry> reactiveHealth;

  DependencyMonitor(
      HealthContributorRegistry health,
      ObjectProvider<ReactiveHealthContributorRegistry> reactiveHealth) {
    this.health = health;
    this.reactiveHealth = reactiveHealth;
  }

  @Override
  public List<Measurement> measurements() {
    // Spring Boot has two lists. Redis is only in the second one.
    return Stream.concat(
            health.stream(),
            reactiveHealth.stream().flatMap(list -> list.asHealthContributors().stream()))
        .filter(entry -> DEPENDENCIES.contains(entry.name()))
        .map(entry ->
            new Measurement(
                "atlas.dependency.up",
                "1 if the service can use it, 0 if not",
                Tags.of("dependency", entry.name()),
                () -> isUp((HealthIndicator) entry.contributor()) ? 1 : 0))
        .toList();
  }

  private static boolean isUp(HealthIndicator dependency) {
    return Status.UP.equals(dependency.health().getStatus());
  }
}
