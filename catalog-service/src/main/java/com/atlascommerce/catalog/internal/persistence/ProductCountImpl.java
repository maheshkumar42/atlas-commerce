package com.atlascommerce.catalog.internal.persistence;

import com.atlascommerce.catalog.internal.domain.Product;
import jakarta.persistence.EntityManager;
import org.springframework.data.jpa.domain.Specification;

/** Spring Data finds this class by its name, and adds it to {@link ProductRepository}. */
class ProductCountImpl implements ProductCount {

  private final EntityManager entities;

  ProductCountImpl(EntityManager entities) {
    this.entities = entities;
  }

  @Override
  public long countUpTo(int maximum, Specification<Product> specification) {
    var cb = entities.getCriteriaBuilder();
    var query = cb.createQuery(Integer.class);
    var product = query.from(Product.class);
    query.select(cb.literal(1)).where(specification.toPredicate(product, query, cb));
    return entities.createQuery(query).setMaxResults(maximum).getResultList().size();
  }
}
