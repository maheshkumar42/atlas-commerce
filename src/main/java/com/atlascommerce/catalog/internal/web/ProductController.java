package com.atlascommerce.catalog.internal.web;

import com.atlascommerce.catalog.internal.application.ProductService;
import com.atlascommerce.catalog.internal.application.ProductView;
import com.atlascommerce.catalog.internal.domain.Money;
import com.atlascommerce.catalog.internal.domain.Sku;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.net.URI;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/products")
class ProductController {

  record CreateRequest(
      @NotNull @Pattern(regexp = Sku.FORMAT) String sku,
      @NotBlank @Size(max = 200) String name,
      @NotNull @Size(max = 5000) String description,
      @NotNull @Positive @Digits(integer = 10, fraction = 2) BigDecimal price,
      @NotNull UUID categoryId) {}

  record ChangeDetailsRequest(
      @NotBlank @Size(max = 200) String name,
      @NotNull @Size(max = 5000) String description,
      @NotNull UUID categoryId,
      @NotNull Long version) {}

  private final ProductService products;

  ProductController(ProductService products) {
    this.products = products;
  }

  @GetMapping("/{id}")
  ProductView get(@PathVariable UUID id) {
    return products.get(id);
  }

  @PostMapping
  ResponseEntity<ProductView> create(@Valid @RequestBody CreateRequest request) {
    ProductView created =
        products.create(
            new Sku(request.sku()),
            request.name(),
            request.description(),
            Money.usd(request.price()),
            request.categoryId());
    return ResponseEntity.created(URI.create("/api/v1/products/" + created.id())).body(created);
  }

  @PutMapping("/{id}")
  ProductView changeDetails(
      @PathVariable UUID id, @Valid @RequestBody ChangeDetailsRequest request) {
    return products.changeDetails(
        id, request.name(), request.description(), request.categoryId(), request.version());
  }

  @PostMapping("/{id}/activate")
  ProductView activate(@PathVariable UUID id) {
    return products.activate(id);
  }

  @PostMapping("/{id}/deactivate")
  ProductView deactivate(@PathVariable UUID id) {
    return products.deactivate(id);
  }
}
