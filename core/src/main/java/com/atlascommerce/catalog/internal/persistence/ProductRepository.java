package com.atlascommerce.catalog.internal.persistence;

import com.atlascommerce.catalog.internal.domain.Product;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Query;

public interface ProductRepository
    extends JpaRepository<Product, UUID>, JpaSpecificationExecutor<Product> {

  /** Loads each product's category in the same query, instead of one extra query per category. */
  @Override
  @EntityGraph(attributePaths = "category")
  Page<Product> findAll(Specification<Product> specification, Pageable pageable);

  @Query("SELECT p FROM Product p WHERE p.sku.value IN :skus")
  List<Product> findBySkus(Set<String> skus);
}
