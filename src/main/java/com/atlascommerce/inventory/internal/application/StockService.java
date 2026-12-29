package com.atlascommerce.inventory.internal.application;

import com.atlascommerce.inventory.internal.domain.StockChange;
import com.atlascommerce.inventory.internal.domain.StockMovement;
import com.atlascommerce.inventory.internal.domain.Warehouse;
import com.atlascommerce.inventory.internal.persistence.StockRepository;
import com.atlascommerce.inventory.internal.persistence.StockRepository.Totals;
import com.atlascommerce.inventory.internal.persistence.WarehouseRepository;
import com.atlascommerce.platform.ConflictException;
import com.atlascommerce.platform.NotFoundException;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional(readOnly = true)
public class StockService {

  private final StockRepository stock;
  private final WarehouseRepository warehouses;

  StockService(StockRepository stock, WarehouseRepository warehouses) {
    this.stock = stock;
    this.warehouses = warehouses;
  }

  public StockView get(String sku) {
    return StockView.of(sku, stock.findStock(sku));
  }

  public List<StockMovement> latestMovements(String sku, UUID warehouseId) {
    findWarehouse(warehouseId);
    return stock.findLatestMovements(sku, warehouseId);
  }

  /**
   * Changes the stock and adds the ledger entry together, or does neither.
   *
   * <p>Repeating a request returns the first result, so a client can safely retry after a timeout.
   */
  @Transactional
  public StockMovement change(StockChange change) {
    stock.lockOperation(change.operationId());
    return stock
        .findMovement(change.operationId())
        .map(earlier -> requireSameRequest(earlier, change))
        .orElseGet(() -> stock.record(change, apply(change)));
  }

  private static StockMovement requireSameRequest(StockMovement earlier, StockChange change) {
    if (!earlier.isResultOf(change)) {
      throw new ConflictException("This idempotency key was already used for another request.");
    }
    return earlier;
  }

  private Totals apply(StockChange change) {
    Warehouse warehouse = findWarehouse(change.warehouseId());
    return switch (change.type()) {
      case RECEIVED -> {
        if (!warehouse.isActive()) {
          throw new ConflictException(
              "Warehouse " + warehouse.getCode() + " is inactive and cannot receive stock.");
        }
        yield stock.add(change);
      }
      case ADJUSTED ->
          stock
              .change(change.warehouseId(), change.sku(), change.quantity(), 0)
              .orElseThrow(() ->
                  new ConflictException(
                      "There are not enough unreserved units of "
                          + change.sku()
                          + " in this warehouse."));
    };
  }

  private Warehouse findWarehouse(UUID id) {
    return warehouses
        .findById(id)
        .orElseThrow(() -> new NotFoundException("Warehouse " + id + " does not exist."));
  }
}
