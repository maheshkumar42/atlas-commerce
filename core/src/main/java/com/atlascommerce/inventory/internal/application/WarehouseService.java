package com.atlascommerce.inventory.internal.application;

import com.atlascommerce.inventory.internal.domain.Warehouse;
import com.atlascommerce.inventory.internal.persistence.WarehouseRepository;
import com.atlascommerce.platform.AuditLog;
import com.atlascommerce.platform.ConflictException;
import com.atlascommerce.platform.Constraints;
import com.atlascommerce.platform.NotFoundException;
import com.atlascommerce.platform.Versions;
import java.util.List;
import java.util.UUID;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional(readOnly = true)
public class WarehouseService {

  private final WarehouseRepository warehouses;
  private final AuditLog audit;

  WarehouseService(WarehouseRepository warehouses, AuditLog audit) {
    this.warehouses = warehouses;
    this.audit = audit;
  }

  public List<WarehouseView> findAll() {
    return warehouses.findAll(Sort.by("code")).stream().map(WarehouseView::of).toList();
  }

  public WarehouseView get(UUID id) {
    return WarehouseView.of(find(id));
  }

  @Transactional
  public WarehouseView create(String code, String name) {
    try {
      return save(new Warehouse(code, name), "warehouse.created", "Code: " + code);
    } catch (DataIntegrityViolationException e) {
      if (Constraints.isViolated("uk_warehouse_code", e)) {
        throw new ConflictException("A warehouse with code " + code + " already exists.");
      }
      throw e;
    }
  }

  @Transactional
  public WarehouseView rename(UUID id, String name, long expectedVersion) {
    Warehouse warehouse = find(id);
    Versions.requireMatch(warehouse, expectedVersion);
    warehouse.rename(name);
    return save(warehouse, "warehouse.renamed", "Name: " + name);
  }

  @Transactional
  public WarehouseView activate(UUID id) {
    Warehouse warehouse = find(id);
    warehouse.activate();
    return save(warehouse, "warehouse.activated", "");
  }

  @Transactional
  public WarehouseView deactivate(UUID id) {
    Warehouse warehouse = find(id);
    warehouse.deactivate();
    return save(warehouse, "warehouse.deactivated", "");
  }

  private WarehouseView save(Warehouse warehouse, String action, String details) {
    WarehouseView view = WarehouseView.of(warehouses.saveAndFlush(warehouse));
    audit.record(action, view.id(), details);
    return view;
  }

  private Warehouse find(UUID id) {
    return warehouses
        .findById(id)
        .orElseThrow(() -> new NotFoundException("Warehouse " + id + " does not exist."));
  }
}
