package com.atlascommerce.cart.internal.web;

import com.atlascommerce.cart.CartView;
import com.atlascommerce.cart.internal.application.CartService;
import com.atlascommerce.platform.Access;
import com.atlascommerce.platform.CurrentUser;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.security.Principal;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** The customer comes from the access token. There is no cart ID that someone could guess. */
@RestController
@PreAuthorize(Access.SHOP)
@RequestMapping("/api/v1/cart")
class CartController {

  record QuantityRequest(@NotNull @Min(1) @Max(99) Integer quantity) {}

  record PromotionRequest(@NotBlank @Size(max = 30) String code) {}

  /** The catalog service checks it too, but nothing else should ever get that far. */
  private static final String SKU = "[A-Z0-9][A-Z0-9-]{2,39}";

  private final CartService carts;

  CartController(CartService carts) {
    this.carts = carts;
  }

  @GetMapping
  CartView get(Principal customer) {
    return carts.get(CurrentUser.id(customer));
  }

  @PutMapping("/items/{sku}")
  CartView setQuantity(
      @PathVariable @Pattern(regexp = SKU) String sku,
      @Valid @RequestBody QuantityRequest request,
      Principal customer) {
    return carts.setQuantity(CurrentUser.id(customer), sku, request.quantity());
  }

  @DeleteMapping("/items/{sku}")
  CartView remove(@PathVariable String sku, Principal customer) {
    return carts.remove(CurrentUser.id(customer), sku);
  }

  @DeleteMapping
  CartView clear(Principal customer) {
    return carts.clear(CurrentUser.id(customer));
  }

  @PutMapping("/promotion")
  CartView applyPromotion(@Valid @RequestBody PromotionRequest request, Principal customer) {
    return carts.applyPromotion(CurrentUser.id(customer), request.code());
  }

  @DeleteMapping("/promotion")
  CartView removePromotion(Principal customer) {
    return carts.removePromotion(CurrentUser.id(customer));
  }
}
