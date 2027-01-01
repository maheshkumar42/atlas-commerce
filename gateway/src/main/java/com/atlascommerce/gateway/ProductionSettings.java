package com.atlascommerce.gateway;

import java.util.TreeSet;
import java.util.regex.Pattern;
import org.springframework.boot.env.OriginTrackedMapPropertySource;
import org.springframework.context.ApplicationContextInitializer;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.Profiles;

/**
 * Stops a service in production if a setting is missing.
 *
 * <p>The defaults in our YAML files are for development, and mean this computer. In production, a
 * forgotten setting would otherwise show up much later, when the first request fails. Somebody who
 * really means this computer can write 127.0.0.1.
 *
 * <p>The services have the same class in the platform, which the gateway does not use.
 */
@Order(Ordered.LOWEST_PRECEDENCE)
class ProductionSettings implements ApplicationContextInitializer<ConfigurableApplicationContext> {

  /** Finds the variable in "${DB_URL:jdbc:postgresql://localhost:5432/atlas}". */
  private static final Pattern VARIABLE = Pattern.compile("\\$\\{([A-Z][A-Z0-9_]*)(:?)");

  @Override
  public void initialize(ConfigurableApplicationContext context) {
    var environment = context.getEnvironment();
    if (!environment.acceptsProfiles(Profiles.of("prod"))) {
      return;
    }
    var missing = new TreeSet<String>();
    for (var source : environment.getPropertySources()) {
      if (source instanceof OriginTrackedMapPropertySource file) {
        file.getSource().forEach((name, value) -> check(name, value, environment, missing));
      }
    }
    if (!missing.isEmpty()) {
      // Only names, because a value can be a password.
      throw new IllegalStateException(
          "These settings are missing in production: " + String.join(", ", missing));
    }
  }

  private static void check(
      String name, Object written, ConfigurableEnvironment environment, TreeSet<String> missing) {
    // Monitoring is optional. Without it, Atlas works as well.
    if (name.startsWith("management.")) {
      return;
    }
    var variable = VARIABLE.matcher(written.toString());
    boolean hasVariable = variable.find();
    boolean required = hasVariable && variable.group(2).isEmpty();
    if (isMissing(name, required, environment)) {
      missing.add(hasVariable ? variable.group(1) : name);
    }
  }

  private static boolean isMissing(
      String name, boolean required, ConfigurableEnvironment environment) {
    try {
      String value = environment.getProperty(name, "");
      return value.contains("localhost") || (required && value.isBlank());
    } catch (IllegalArgumentException e) {
      // A variable without a value and without a default.
      return true;
    }
  }
}
