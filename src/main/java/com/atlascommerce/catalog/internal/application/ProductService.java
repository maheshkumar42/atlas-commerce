package com.atlascommerce.catalog.internal.application;

import com.atlascommerce.catalog.internal.domain.Category;
import com.atlascommerce.catalog.internal.domain.Money;
import com.atlascommerce.catalog.internal.domain.Product;
import com.atlascommerce.catalog.internal.domain.Sku;
import com.atlascommerce.catalog.internal.persistence.CategoryRepository;
import com.atlascommerce.catalog.internal.persistence.PriceChangeRepository;
import com.atlascommerce.catalog.internal.persistence.ProductRepository;
import com.atlascommerce.platform.ConflictException;
import com.atlascommerce.platform.Constraints;
import com.atlascommerce.platform.NotFoundException;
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

  private final ProductRepository products;
  private final CategoryRepository categories;
  private final PriceChangeRepository priceChanges;

  ProductService(
      ProductRepository products,
      CategoryRepository categories,
      PriceChangeRepository priceChanges) {
    this.products = products;
    this.categories = categories;
    this.priceChanges = priceChanges;
  }

  public PageView<ProductSummary> search(ProductSearch search) {
    return PageView.of(
        products.findAll(search.specification(), search.pageable()).map(ProductSummary::of));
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
      return ProductView.of(products.saveAndFlush(product));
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
    return ProductView.of(products.saveAndFlush(product));
  }

  /** Saves the new price and its history record together, or neither. */
  @Transactional
  @CacheEvict(cacheNames = ProductCacheConfiguration.PRODUCTS, key = "#id")
  public ProductView changePrice(UUID id, Money newPrice, long expectedVersion) {
    Product product = find(id);
    Versions.requireMatch(product, expectedVersion);
    product.changePrice(newPrice).ifPresent(priceChanges::save);
    return ProductView.of(products.saveAndFlush(product));
  }

  @Transactional
  @CacheEvict(cacheNames = ProductCacheConfiguration.PRODUCTS, key = "#id")
  public ProductView activate(UUID id) {
    Product product = find(id);
    product.activate();
    return ProductView.of(products.saveAndFlush(product));
  }

  @Transactional
  @CacheEvict(cacheNames = ProductCacheConfiguration.PRODUCTS, key = "#id")
  public ProductView deactivate(UUID id) {
    Product product = find(id);
    product.deactivate();
    return ProductView.of(products.saveAndFlush(product));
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
