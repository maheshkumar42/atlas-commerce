package com.atlascommerce.cart.internal.application;

import com.atlascommerce.cart.internal.domain.Promotion;
import com.atlascommerce.cart.internal.persistence.PromotionRepository;
import com.atlascommerce.platform.AuditLog;
import com.atlascommerce.platform.ConflictException;
import com.atlascommerce.platform.Constraints;
import com.atlascommerce.platform.NotFoundException;
import java.util.List;
import java.util.UUID;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional
public class PromotionService {

  private final PromotionRepository promotions;
  private final AuditLog audit;

  PromotionService(PromotionRepository promotions, AuditLog audit) {
    this.promotions = promotions;
    this.audit = audit;
  }

  @Transactional(readOnly = true)
  public List<PromotionView> findAll() {
    return promotions.findAll(Sort.by("code")).stream().map(PromotionView::of).toList();
  }

  public PromotionView create(Promotion promotion) {
    try {
      PromotionView view = PromotionView.of(promotions.saveAndFlush(promotion));
      audit.record(
          "promotion.created",
          view.id(),
          "%s: %s %s".formatted(view.code(), view.value(), view.type()));
      return view;
    } catch (DataIntegrityViolationException e) {
      if (Constraints.isViolated("uk_promotion_code", e)) {
        throw new ConflictException("The code " + promotion.getCode() + " already exists.");
      }
      throw e;
    }
  }

  /** Carts that use the code lose the discount at once. */
  public PromotionView deactivate(UUID id) {
    Promotion promotion =
        promotions
            .findById(id)
            .orElseThrow(() -> new NotFoundException("Promotion " + id + " does not exist."));
    promotion.deactivate();
    PromotionView view = PromotionView.of(promotions.saveAndFlush(promotion));
    audit.record("promotion.deactivated", id, view.code());
    return view;
  }
}
