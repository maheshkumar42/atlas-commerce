package com.atlascommerce.cart.internal.web;

import com.atlascommerce.cart.internal.application.PromotionService;
import com.atlascommerce.cart.internal.application.PromotionView;
import com.atlascommerce.cart.internal.domain.Promotion;
import com.atlascommerce.platform.Access;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@PreAuthorize(Access.MANAGE_CATALOG)
@RequestMapping("/api/v1/promotions")
class PromotionController {

  record CreatePromotionRequest(
      @NotNull @Pattern(regexp = Promotion.CODE_FORMAT) String code,
      @NotNull Promotion.Type type,
      @NotNull @Positive @Digits(integer = 10, fraction = 2) BigDecimal value,
      @NotNull @PositiveOrZero @Digits(integer = 10, fraction = 2) BigDecimal minimumSubtotal,
      @NotNull Instant startsAt,
      @NotNull Instant endsAt) {

    @Schema(hidden = true)
    @AssertTrue(message = "a percentage must not be greater than 100")
    boolean isPercentageValid() {
      return type != Promotion.Type.PERCENT
          || value == null
          || value.compareTo(BigDecimal.valueOf(100)) <= 0;
    }

    @Schema(hidden = true)
    @AssertTrue(message = "startsAt must be before endsAt")
    boolean isPeriodValid() {
      return startsAt == null || endsAt == null || startsAt.isBefore(endsAt);
    }
  }

  private final PromotionService promotions;

  PromotionController(PromotionService promotions) {
    this.promotions = promotions;
  }

  @GetMapping
  List<PromotionView> findAll() {
    return promotions.findAll();
  }

  @PostMapping
  @ResponseStatus(HttpStatus.CREATED)
  PromotionView create(@Valid @RequestBody CreatePromotionRequest request) {
    return promotions.create(
        new Promotion(
            request.code(),
            request.type(),
            request.value(),
            request.minimumSubtotal(),
            request.startsAt(),
            request.endsAt()));
  }

  @PostMapping("/{id}/deactivate")
  PromotionView deactivate(@PathVariable UUID id) {
    return promotions.deactivate(id);
  }
}
