package com.atlascommerce.catalog.internal.web;

import com.atlascommerce.catalog.CatalogProduct;
import com.atlascommerce.catalog.ProductCatalog;
import com.atlascommerce.platform.Access;
import io.swagger.v3.oas.annotations.Hidden;
import jakarta.validation.constraints.Size;
import java.util.Collection;
import java.util.Set;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** For other services, not for people. The folder "contracts" describes it. */
@Hidden
@RestController
@PreAuthorize(Access.READ_PRODUCTS)
@RequestMapping("/internal/v1/products")
class InternalProductController {

  record Products(Collection<CatalogProduct> products) {}

  private final ProductCatalog catalog;

  InternalProductController(ProductCatalog catalog) {
    this.catalog = catalog;
  }

  /** Unknown SKUs are missing from the answer. */
  @GetMapping
  Products find(@RequestParam @Size(max = 100) Set<String> sku) {
    return new Products(catalog.find(sku).values());
  }
}
