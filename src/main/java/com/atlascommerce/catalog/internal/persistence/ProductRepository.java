package com.atlascommerce.catalog.internal.persistence;

import com.atlascommerce.catalog.internal.domain.Product;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface ProductRepository extends JpaRepository<Product, UUID> {}
