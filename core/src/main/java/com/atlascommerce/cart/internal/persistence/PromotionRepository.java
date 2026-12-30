package com.atlascommerce.cart.internal.persistence;

import com.atlascommerce.cart.internal.domain.Promotion;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface PromotionRepository extends JpaRepository<Promotion, UUID> {

  Optional<Promotion> findByCode(String code);
}
