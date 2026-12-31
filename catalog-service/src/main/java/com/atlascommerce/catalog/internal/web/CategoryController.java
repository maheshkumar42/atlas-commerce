package com.atlascommerce.catalog.internal.web;

import com.atlascommerce.catalog.internal.application.CategoryService;
import com.atlascommerce.catalog.internal.application.CategoryView;
import com.atlascommerce.platform.Access;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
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
@PreAuthorize(Access.MANAGE_CATALOG)
@RequestMapping("/api/v1/categories")
class CategoryController {

  record CreateRequest(@NotBlank @Size(max = 100) String name) {}

  record RenameRequest(@NotBlank @Size(max = 100) String name, @NotNull Long version) {}

  private final CategoryService categories;

  CategoryController(CategoryService categories) {
    this.categories = categories;
  }

  @GetMapping
  @PreAuthorize(Access.PUBLIC)
  List<CategoryView> findAll() {
    return categories.findAll();
  }

  @GetMapping("/{id}")
  @PreAuthorize(Access.PUBLIC)
  CategoryView get(@PathVariable UUID id) {
    return categories.get(id);
  }

  @PostMapping
  ResponseEntity<CategoryView> create(@Valid @RequestBody CreateRequest request) {
    CategoryView created = categories.create(request.name());
    return ResponseEntity.created(URI.create("/api/v1/categories/" + created.id())).body(created);
  }

  @PutMapping("/{id}")
  CategoryView rename(@PathVariable UUID id, @Valid @RequestBody RenameRequest request) {
    return categories.rename(id, request.name(), request.version());
  }
}
