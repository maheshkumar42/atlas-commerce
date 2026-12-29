package com.atlascommerce.inventory.internal.application;

import com.atlascommerce.inventory.internal.domain.Warehouse;
import java.util.UUID;

public record WarehouseView(UUID id, String code, String name, boolean active, long version) {

  static WarehouseView of(Warehouse warehouse) {
    return new WarehouseView(
        warehouse.getId(),
        warehouse.getCode(),
        warehouse.getName(),
        warehouse.isActive(),
        warehouse.getVersion());
  }
}
