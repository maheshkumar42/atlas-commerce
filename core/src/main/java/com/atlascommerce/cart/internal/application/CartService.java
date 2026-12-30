package com.atlascommerce.cart.internal.application;

import com.atlascommerce.cart.CartView;
import com.atlascommerce.cart.ShoppingCarts;
import com.atlascommerce.cart.internal.domain.PricingRules;
import com.atlascommerce.cart.internal.domain.Promotion;
import com.atlascommerce.cart.internal.persistence.CartRepository;
import com.atlascommerce.cart.internal.persistence.CartRepository.Line;
import com.atlascommerce.cart.internal.persistence.PromotionRepository;
import com.atlascommerce.catalog.CatalogProduct;
import com.atlascommerce.catalog.ProductCatalog;
import com.atlascommerce.platform.ConflictException;
import com.atlascommerce.platform.Money;
import com.atlascommerce.platform.NotFoundException;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/** Every method works on the customer's own cart, so nobody can reach another one. */
@Service
@Transactional
public class CartService implements ShoppingCarts {

  private static final int MAXIMUM_LINES = 50;

  private final CartRepository carts;
  private final PromotionRepository promotions;
  private final ProductCatalog catalog;
  private final PricingRules rules;

  CartService(
      CartRepository carts,
      PromotionRepository promotions,
      ProductCatalog catalog,
      PricingRules rules) {
    this.carts = carts;
    this.promotions = promotions;
    this.catalog = catalog;
    this.rules = rules;
  }

  /**
   * Calculates the cart with the prices of this moment. The isolation level makes every query see
   * the same moment, so the revision always belongs to the items.
   */
  @Override
  @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
  public CartView get(UUID customerId) {
    List<Line> lines = carts.findLines(customerId);
    var products = catalog.find(lines.stream().map(Line::sku).collect(Collectors.toSet()));
    List<CartView.Item> items =
        lines.stream().map(line -> item(line, products.get(line.sku()))).toList();

    Money subtotal =
        items.stream()
            .filter(CartView.Item::available)
            .map(CartView.Item::lineTotal)
            .reduce(Money.ZERO, Money::plus);
    Instant now = Instant.now();
    Promotion promotion =
        carts.findPromotionId(customerId).flatMap(promotions::findById).orElse(null);
    Money discount = promotion == null ? Money.ZERO : promotion.discount(subtotal, now);

    return new CartView(
        carts.findRevision(customerId).orElse(null),
        items,
        promotion == null ? null : promotion.getCode(),
        promotion == null ? null : promotion.problem(subtotal, now).orElse(null),
        rules.totals(subtotal, discount),
        !items.isEmpty() && items.stream().allMatch(CartView.Item::available));
  }

  /** Sets the quantity instead of adding to it, so repeating a request changes nothing. */
  public CartView setQuantity(UUID customerId, String sku, int quantity) {
    CatalogProduct product = catalog.find(Set.of(sku)).get(sku);
    if (product == null || !product.active()) {
      throw new NotFoundException("We do not sell a product with SKU " + sku + ".");
    }
    carts.open(customerId);
    carts.setQuantity(customerId, sku, quantity);
    if (carts.findLines(customerId).size() > MAXIMUM_LINES) {
      throw new ConflictException(
          "A cart can have at most " + MAXIMUM_LINES + " different products.");
    }
    return get(customerId);
  }

  public CartView remove(UUID customerId, String sku) {
    carts.open(customerId);
    carts.remove(customerId, sku);
    return get(customerId);
  }

  public CartView clear(UUID customerId) {
    carts.open(customerId);
    carts.clear(customerId);
    return get(customerId);
  }

  @Override
  public void clearIfUnchanged(UUID customerId, UUID revision) {
    carts.deleteIfUnchanged(customerId, revision);
  }

  public CartView applyPromotion(UUID customerId, String code) {
    Promotion promotion =
        promotions
            .findByCode(code.strip().toUpperCase(Locale.ROOT))
            .filter(found -> found.isRunning(Instant.now()))
            .orElseThrow(() -> new NotFoundException("This code is not valid."));
    carts.open(customerId);
    carts.setPromotion(customerId, promotion.getId());
    return get(customerId);
  }

  public CartView removePromotion(UUID customerId) {
    carts.open(customerId);
    carts.setPromotion(customerId, null);
    return get(customerId);
  }

  @Scheduled(initialDelay = 2, fixedDelay = 60, timeUnit = TimeUnit.MINUTES)
  public void deleteExpired() {
    carts.deleteExpired();
  }

  private static CartView.Item item(Line line, CatalogProduct product) {
    if (product == null) {
      return new CartView.Item(
          line.sku(), line.sku(), Money.ZERO, line.quantity(), Money.ZERO, false);
    }
    return new CartView.Item(
        line.sku(),
        product.name(),
        product.price(),
        line.quantity(),
        product.price().times(line.quantity()),
        product.active());
  }
}
