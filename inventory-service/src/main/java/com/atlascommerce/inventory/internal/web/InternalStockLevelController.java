package com.atlascommerce.inventory.internal.web;

import com.atlascommerce.inventory.StockLevel;
import com.atlascommerce.inventory.StockLevels;
import com.atlascommerce.platform.Access;
import io.swagger.v3.oas.annotations.Hidden;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import java.util.List;
import java.util.UUID;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Lets the reports copy the stock numbers. The folder "contracts" describes it. */
@Hidden
@RestController
@PreAuthorize(Access.COPY_STOCK)
@RequestMapping("/internal/v1/stock-levels")
class InternalStockLevelController {

  record Levels(List<StockLevel> levels) {}

  private final StockLevels levels;

  InternalStockLevelController(StockLevels levels) {
    this.levels = levels;
  }

  /** Continues after the given stock level. Without one, it starts at the beginning. */
  @GetMapping
  Levels findNext(
      @RequestParam(required = false) String afterSku,
      @RequestParam(required = false) UUID afterWarehouseId,
      @RequestParam @Min(1) @Max(1000) int limit) {
    return new Levels(levels.findNext(afterSku, afterWarehouseId, limit));
  }
}
