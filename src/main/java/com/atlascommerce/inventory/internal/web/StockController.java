package com.atlascommerce.inventory.internal.web;

import com.atlascommerce.inventory.internal.application.StockReconciliation;
import com.atlascommerce.inventory.internal.application.StockService;
import com.atlascommerce.inventory.internal.application.StockView;
import com.atlascommerce.inventory.internal.domain.StockChange;
import com.atlascommerce.inventory.internal.domain.StockDiscrepancy;
import com.atlascommerce.inventory.internal.domain.StockMovement;
import com.atlascommerce.platform.Access;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.UUID;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Every change needs an Idempotency-Key header: a new UUID, reused only to retry that change. */
@RestController
@PreAuthorize(Access.MANAGE_STOCK)
@RequestMapping("/api/v1/stock")
class StockController {

  private static final String IDEMPOTENCY_KEY = "Idempotency-Key";

  record ReceiveStockRequest(
      @NotNull UUID warehouseId,
      @NotNull @Pattern(regexp = StockChange.SKU_FORMAT) String sku,
      @NotNull @Min(1) @Max(1_000_000) Integer quantity,
      @NotBlank @Size(max = 200) String reason) {}

  record AdjustStockRequest(
      @NotNull UUID warehouseId,
      @NotNull @Pattern(regexp = StockChange.SKU_FORMAT) String sku,
      @NotNull @Min(-1_000_000) @Max(1_000_000) Integer quantity,
      @NotBlank @Size(max = 200) String reason) {

    @Schema(hidden = true)
    @AssertTrue(message = "quantity must not be zero")
    boolean isQuantityNotZero() {
      return quantity == null || quantity != 0;
    }
  }

  private final StockService stock;
  private final StockReconciliation reconciliation;

  StockController(StockService stock, StockReconciliation reconciliation) {
    this.stock = stock;
    this.reconciliation = reconciliation;
  }

  @GetMapping("/discrepancies")
  List<StockDiscrepancy> discrepancies() {
    return reconciliation.findDiscrepancies();
  }

  @PostMapping("/{sku}/rebuild")
  StockView rebuild(@PathVariable String sku, @RequestParam UUID warehouseId) {
    return reconciliation.rebuild(sku, warehouseId);
  }

  @GetMapping("/{sku}")
  @PreAuthorize(Access.READ_STOCK)
  StockView get(@PathVariable String sku) {
    return stock.get(sku);
  }

  @GetMapping("/{sku}/movements")
  @PreAuthorize(Access.READ_STOCK)
  List<StockMovement> movements(@PathVariable String sku, @RequestParam UUID warehouseId) {
    return stock.latestMovements(sku, warehouseId);
  }

  @PostMapping("/receipts")
  StockMovement receive(
      @RequestHeader(IDEMPOTENCY_KEY) UUID operationId,
      @Valid @RequestBody ReceiveStockRequest request) {
    return stock.change(
        new StockChange(
            operationId,
            request.warehouseId(),
            request.sku(),
            StockChange.Type.RECEIVED,
            request.quantity(),
            request.reason()));
  }

  @PostMapping("/adjustments")
  StockMovement adjust(
      @RequestHeader(IDEMPOTENCY_KEY) UUID operationId,
      @Valid @RequestBody AdjustStockRequest request) {
    return stock.change(
        new StockChange(
            operationId,
            request.warehouseId(),
            request.sku(),
            StockChange.Type.ADJUSTED,
            request.quantity(),
            request.reason()));
  }
}
