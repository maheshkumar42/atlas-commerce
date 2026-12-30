package com.atlascommerce.catalog.internal.persistence;

import com.atlascommerce.catalog.internal.domain.PriceChange;
import java.util.List;
import java.util.UUID;
import org.springframework.data.repository.Repository;

/** Offers no update or delete, because price history must not be rewritten. */
public interface PriceChangeRepository extends Repository<PriceChange, UUID> {

  PriceChange save(PriceChange change);

  List<PriceChange> findTop100ByProductIdOrderByChangedAtDescIdDesc(UUID productId);
}
