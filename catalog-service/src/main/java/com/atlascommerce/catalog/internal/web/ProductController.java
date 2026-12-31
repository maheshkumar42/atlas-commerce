package com.atlascommerce.catalog.internal.web;

import com.atlascommerce.catalog.internal.application.PriceChangeView;
import com.atlascommerce.catalog.internal.application.ProductSearch;
import com.atlascommerce.catalog.internal.application.ProductService;
import com.atlascommerce.catalog.internal.application.ProductSummary;
import com.atlascommerce.catalog.internal.application.ProductView;
import com.atlascommerce.catalog.internal.domain.Sku;
import com.atlascommerce.platform.Access;
import com.atlascommerce.platform.Money;
import com.atlascommerce.platform.PageView;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.net.URI;
import java.util.List;
import java.util.UUID;
import org.springdoc.core.annotations.ParameterObject;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@PreAuthorize(Access.MANAGE_CATALOG)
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

  record ChangePriceRequest(
      @NotNull @Positive @Digits(integer = 10, fraction = 2) BigDecimal price,
      @NotNull Long version) {}

  record SearchRequest(
      @Size(max = 100) String q,
      UUID categoryId,
      @PositiveOrZero BigDecimal minPrice,
      @PositiveOrZero BigDecimal maxPrice,
      ProductSearch.Order sort,
      @Min(0) @Max(500) Integer page,
      @Min(1) @Max(100) Integer size) {

    SearchRequest {
      sort = sort == null ? ProductSearch.Order.NEWEST : sort;
      page = page == null ? 0 : page;
      size = size == null ? 20 : size;
    }

    @Schema(hidden = true)
    @AssertTrue(message = "minPrice must not be greater than maxPrice")
    boolean isPriceRangeValid() {
      return minPrice == null || maxPrice == null || minPrice.compareTo(maxPrice) <= 0;
    }

    ProductSearch toSearch() {
      return new ProductSearch(q, categoryId, minPrice, maxPrice, sort, page, size);
    }
  }

  private final ProductService products;

  ProductController(ProductService products) {
    this.products = products;
  }

  /** "totalItems" stops at 1,000, which then means "1,000 or more". Later pages still work. */
  @GetMapping
  @PreAuthorize(Access.PUBLIC)
  PageView<ProductSummary> search(@Valid @ParameterObject @ModelAttribute SearchRequest request) {
    return products.search(request.toSearch());
  }

  @GetMapping("/{id}/price-history")
  List<PriceChangeView> priceHistory(@PathVariable UUID id) {
    return products.priceHistory(id);
  }

  @GetMapping("/{id}")
  @PreAuthorize(Access.PUBLIC)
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

  @PutMapping("/{id}/price")
  ProductView changePrice(@PathVariable UUID id, @Valid @RequestBody ChangePriceRequest request) {
    return products.changePrice(id, Money.usd(request.price()), request.version());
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
