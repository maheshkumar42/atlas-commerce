package com.atlascommerce.inventory.internal.persistence;

import com.atlascommerce.inventory.internal.domain.Warehouse;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface WarehouseRepository extends JpaRepository<Warehouse, UUID> {}
