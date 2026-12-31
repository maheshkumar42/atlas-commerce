package com.atlascommerce.catalog.internal.application;

import com.atlascommerce.catalog.internal.domain.Category;
import com.atlascommerce.catalog.internal.domain.PriceChange;
import com.atlascommerce.catalog.internal.domain.Product;
import com.atlascommerce.catalog.internal.domain.Sku;
import com.atlascommerce.catalog.internal.persistence.CategoryRepository;
import com.atlascommerce.catalog.internal.persistence.PriceChangeRepository;
import com.atlascommerce.catalog.internal.persistence.ProductRepository;
import com.atlascommerce.platform.AuditLog;
import com.atlascommerce.platform.ConflictException;
import com.atlascommerce.platform.Constraints;
import com.atlascommerce.platform.Money;
import com.atlascommerce.platform.NotFoundException;
import com.atlascommerce.platform.PageView;
import com.atlascommerce.platform.Versions;
import java.util.List;
import java.util.UUID;
import org.springframework.cache.annotation.CacheEvict;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional(readOnly = true)
public class ProductService {

  static final int MOST_COUNTED = 1000;

  private final ProductRepository products;
  private final CategoryRepository categories;
  private final PriceChangeRepository priceChanges;
  private final AuditLog audit;

  ProductService(
      ProductRepository products,
      CategoryRepository categories,
      PriceChangeRepository priceChanges,
      AuditLog audit) {
    this.products = products;
    this.categories = categories;
    this.priceChanges = priceChanges;
    this.audit = audit;
  }

  /** Counts only up to {@link #MOST_COUNTED} products, because counting takes most of the time. */
  public PageView<ProductSummary> search(ProductSearch search) {
    var specification = search.specification();
    var found =
        products.findBy(specification, query -> query.project("category").slice(search.pageable()));
    // The last page tells the number without counting.
    boolean isLast = !found.hasNext() && found.hasContent();
    long total =
        isLast
            ? Math.min(MOST_COUNTED, search.pageable().getOffset() + found.getNumberOfElements())
            : products.countUpTo(MOST_COUNTED, specification);
    int size = found.getSize();
    // Not with PageImpl, which replaces the total with its own on pages after the limit.
    return new PageView<>(
        found.map(ProductSummary::of).getContent(),
        found.getNumber(),
        size,
        total,
        Math.ceilDiv((int) total, size));
  }

  public List<PriceChangeView> priceHistory(UUID id) {
    find(id);
    return priceChanges.findTop100ByProductIdOrderByChangedAtDescIdDesc(id).stream()
        .map(PriceChangeView::of)
        .toList();
  }

  @Cacheable(cacheNames = ProductCacheConfiguration.PRODUCTS, key = "#id")
  public ProductView get(UUID id) {
    return ProductView.of(find(id));
  }

  @Transactional
  public ProductView create(
      Sku sku, String name, String description, Money price, UUID categoryId) {
    var product = new Product(sku, name, description, price, findCategory(categoryId));
    try {
      return save(product, "product.created", "SKU " + sku.value());
    } catch (DataIntegrityViolationException e) {
      if (Constraints.isViolated("uk_product_sku", e)) {
        throw new ConflictException("A product with SKU " + sku.value() + " already exists.");
      }
      throw e;
    }
  }

  @Transactional
  @CacheEvict(cacheNames = ProductCacheConfiguration.PRODUCTS, key = "#id")
  public ProductView changeDetails(
      UUID id, String name, String description, UUID categoryId, long expectedVersion) {
    Product product = find(id);
    Versions.requireMatch(product, expectedVersion);
    product.changeDetails(name, description, findCategory(categoryId));
    return save(product, "product.details-changed", "Name: " + name);
  }

  /** Saves the new price and its history record together, or neither. */
  @Transactional
  @CacheEvict(cacheNames = ProductCacheConfiguration.PRODUCTS, key = "#id")
  public ProductView changePrice(UUID id, Money newPrice, long expectedVersion) {
    Product product = find(id);
    Versions.requireMatch(product, expectedVersion);
    PriceChange change = product.changePrice(newPrice).orElse(null);
    if (change == null) {
      return ProductView.of(product);
    }
    priceChanges.save(change);
    String details = "From " + change.getOldAmount() + " to " + change.getNewAmount();
    return save(product, "product.price-changed", details);
  }

  @Transactional
  @CacheEvict(cacheNames = ProductCacheConfiguration.PRODUCTS, key = "#id")
  public ProductView activate(UUID id) {
    Product product = find(id);
    product.activate();
    return save(product, "product.activated", "");
  }

  @Transactional
  @CacheEvict(cacheNames = ProductCacheConfiguration.PRODUCTS, key = "#id")
  public ProductView deactivate(UUID id) {
    Product product = find(id);
    product.deactivate();
    return save(product, "product.deactivated", "");
  }

  private ProductView save(Product product, String action, String details) {
    ProductView view = ProductView.of(products.saveAndFlush(product));
    audit.record(action, view.id(), details);
    return view;
  }

  private Product find(UUID id) {
    return products
        .findById(id)
        .orElseThrow(() -> new NotFoundException("Product " + id + " does not exist."));
  }

  private Category findCategory(UUID id) {
    return categories
        .findById(id)
        .orElseThrow(() -> new NotFoundException("Category " + id + " does not exist."));
  }
}
