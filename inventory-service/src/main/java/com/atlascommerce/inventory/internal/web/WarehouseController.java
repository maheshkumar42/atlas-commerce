package com.atlascommerce.inventory.internal.web;

import com.atlascommerce.inventory.internal.application.WarehouseService;
import com.atlascommerce.inventory.internal.application.WarehouseView;
import com.atlascommerce.inventory.internal.domain.Warehouse;
import com.atlascommerce.platform.Access;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.net.URI;
import java.util.List;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@PreAuthorize(Access.MANAGE_STOCK)
@RequestMapping("/api/v1/warehouses")
class WarehouseController {

  record CreateWarehouseRequest(
      @NotNull @Pattern(regexp = Warehouse.CODE_FORMAT) String code,
      @NotBlank @Size(max = 100) String name) {}

  record RenameWarehouseRequest(@NotBlank @Size(max = 100) String name, @NotNull Long version) {}

  private final WarehouseService warehouses;

  WarehouseController(WarehouseService warehouses) {
    this.warehouses = warehouses;
  }

  @GetMapping
  @PreAuthorize(Access.READ_STOCK)
  List<WarehouseView> findAll() {
    return warehouses.findAll();
  }

  @GetMapping("/{id}")
  @PreAuthorize(Access.READ_STOCK)
  WarehouseView get(@PathVariable UUID id) {
    return warehouses.get(id);
  }

  @PostMapping
  ResponseEntity<WarehouseView> create(@Valid @RequestBody CreateWarehouseRequest request) {
    WarehouseView created = warehouses.create(request.code(), request.name());
    return ResponseEntity.created(URI.create("/api/v1/warehouses/" + created.id())).body(created);
  }

  @PutMapping("/{id}")
  WarehouseView rename(@PathVariable UUID id, @Valid @RequestBody RenameWarehouseRequest request) {
    return warehouses.rename(id, request.name(), request.version());
  }

  @PostMapping("/{id}/activate")
  WarehouseView activate(@PathVariable UUID id) {
    return warehouses.activate(id);
  }

  @PostMapping("/{id}/deactivate")
  WarehouseView deactivate(@PathVariable UUID id) {
    return warehouses.deactivate(id);
  }
}
