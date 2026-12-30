package com.atlascommerce.identity.internal.domain;

import java.util.Set;

/** What a person does in the business, and the permissions needed for it. */
public enum Role {
  CUSTOMER("orders:place"),
  INVENTORY_MANAGER("catalog:manage", "stock:read", "stock:manage"),
  ORDER_MANAGER("orders:manage", "stock:read", "reports:read"),
  WAREHOUSE_MANAGER("stock:read", "shipments:manage"),
  PAYMENT_ADMIN("payments:manage", "reports:read"),
  SYSTEM_ADMIN("users:manage", "audit:read", "events:manage");

  private final Set<String> permissions;

  Role(String... permissions) {
    this.permissions = Set.of(permissions);
  }

  public Set<String> permissions() {
    return permissions;
  }
}
