package com.atlascommerce.identity.internal.domain;

import java.util.Arrays;
import java.util.Optional;
import java.util.Set;

/** A service that may call the internal API, and only what it needs from it. */
public enum ServiceAccount {
  CORE(
      "core",
      "payments:process",
      "shipments:process",
      "shipments:track",
      "products:read",
      "stock:reserve",
      "stock:copy"),
  NOTIFICATION_SERVICE("notification-service", "customers:read", "shipments:track");

  private final String serviceName;
  private final Set<String> permissions;

  ServiceAccount(String serviceName, String... permissions) {
    this.serviceName = serviceName;
    this.permissions = Set.of(permissions);
  }

  public static Optional<ServiceAccount> find(String serviceName) {
    return Arrays.stream(values())
        .filter(account -> account.serviceName.equals(serviceName))
        .findFirst();
  }

  public String serviceName() {
    return serviceName;
  }

  public Set<String> permissions() {
    return permissions;
  }
}
