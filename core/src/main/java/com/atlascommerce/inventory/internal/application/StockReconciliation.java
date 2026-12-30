package com.atlascommerce.inventory.internal.application;

import com.atlascommerce.inventory.internal.domain.StockDiscrepancy;
import com.atlascommerce.inventory.internal.persistence.StockRepository;
import com.atlascommerce.platform.AuditLog;
import com.atlascommerce.platform.NotFoundException;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Finds and repairs stock totals that do not agree with the ledger. */
@Service
public class StockReconciliation {

  private static final Logger log = LoggerFactory.getLogger(StockReconciliation.class);

  private final StockRepository stock;
  private final AuditLog audit;

  StockReconciliation(StockRepository stock, AuditLog audit) {
    this.stock = stock;
    this.audit = audit;
  }

  @Transactional(readOnly = true)
  public List<StockDiscrepancy> findDiscrepancies() {
    return stock.findDiscrepancies();
  }

  /** The ledger is the truth, because it cannot be edited. */
  @Transactional
  public StockView rebuild(String sku, UUID warehouseId) {
    if (!stock.lock(sku, warehouseId)) {
      throw new NotFoundException("Warehouse " + warehouseId + " has no stock of " + sku + ".");
    }
    StockView before = StockView.of(sku, stock.findStock(sku));
    stock.rebuildFromLedger(sku, warehouseId);
    StockView after = StockView.of(sku, stock.findStock(sku));
    audit.record("stock.rebuilt", sku, "In warehouse " + warehouseId);
    log.warn("Rebuilt stock from the ledger. Before: {}. After: {}", before, after);
    return after;
  }
}
