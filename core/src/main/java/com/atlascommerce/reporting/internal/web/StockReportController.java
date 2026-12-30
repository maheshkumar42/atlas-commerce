package com.atlascommerce.reporting.internal.web;

import com.atlascommerce.platform.Access;
import com.atlascommerce.platform.PageRequest;
import com.atlascommerce.platform.PageView;
import com.atlascommerce.reporting.internal.application.StockReports;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import java.util.List;
import java.util.UUID;
import org.springdoc.core.annotations.ParameterObject;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Reports about the stock. The numbers are up to 5 minutes old. */
@RestController
@PreAuthorize(Access.READ_STOCK)
@RequestMapping("/api/v1/reports")
class StockReportController {

  private final StockReports reports;

  StockReportController(StockReports reports) {
    this.reports = reports;
  }

  @GetMapping("/stock")
  PageView<StockReports.Item> stock(
      @RequestParam(required = false) UUID warehouseId,
      @Valid @ParameterObject @ModelAttribute PageRequest page) {
    return reports.findItems(warehouseId, page.page(), page.size());
  }

  @GetMapping("/warehouses")
  List<StockReports.Warehouse> warehouses() {
    return reports.findWarehouses();
  }

  /** Products with fewer available units than this, in all warehouses together. */
  @GetMapping("/low-stock")
  List<StockReports.LowStock> lowStock(
      @RequestParam(defaultValue = "10") @Min(1) @Max(1_000_000) int below) {
    return reports.findLowStock(below);
  }
}
