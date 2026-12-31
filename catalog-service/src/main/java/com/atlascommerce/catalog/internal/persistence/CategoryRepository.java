package com.atlascommerce.catalog.internal.persistence;

import com.atlascommerce.catalog.internal.domain.Category;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface CategoryRepository extends JpaRepository<Category, UUID> {}
