package com.atlascommerce.inventory.internal.persistence;

import com.atlascommerce.inventory.internal.domain.StockChange;
import com.atlascommerce.inventory.internal.domain.StockMovement;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * Changes stock with single SQL statements.
 *
 * <p>PostgreSQL locks the row, checks it and changes it in one step. Reading the stock into Java
 * first would let two requests act on the same old number.
 */
@Repository
public class StockRepository {

  /** The totals of one stock item right after a change. */
  public record Totals(long onHand, long reserved) {}

  /** The stock of one product in one warehouse. */
  public record WarehouseStock(
      UUID warehouseId, String warehouseCode, long onHand, long reserved, long available) {}

  private final JdbcClient jdbc;

  StockRepository(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  /**
   * Makes requests with the same operation ID wait for each other until the transaction ends.
   * Others are not affected.
   */
  public void lockOperation(UUID operationId) {
    jdbc.sql("SELECT pg_advisory_xact_lock(hashtextextended(:id, 0))")
        .param("id", operationId.toString())
        .query((row, number) -> number)
        .single();
  }

  /** Adds units, and creates the stock item if this is its first delivery. */
  public Totals add(StockChange change) {
    return jdbc.sql(
            """
            INSERT INTO inventory.stock_item AS item (sku, warehouse_id, on_hand)
            VALUES (:sku, :warehouseId, :quantity)
            ON CONFLICT (sku, warehouse_id) DO UPDATE
                SET on_hand = item.on_hand + excluded.on_hand, updated_at = now()
            RETURNING on_hand, reserved
            """)
        .param("sku", change.sku())
        .param("warehouseId", change.warehouseId())
        .param("quantity", change.quantity())
        .query(Totals.class)
        .single();
  }

  /** Corrects the units on hand, unless that would leave fewer units than are reserved. */
  public Optional<Totals> adjust(StockChange change) {
    return jdbc.sql(
            """
            UPDATE inventory.stock_item
            SET on_hand = on_hand + :quantity, updated_at = now()
            WHERE sku = :sku AND warehouse_id = :warehouseId AND on_hand + :quantity >= reserved
            RETURNING on_hand, reserved
            """)
        .param("sku", change.sku())
        .param("warehouseId", change.warehouseId())
        .param("quantity", change.quantity())
        .query(Totals.class)
        .optional();
  }

  public StockMovement record(StockChange change, Totals after) {
    return jdbc.sql(
            """
            INSERT INTO inventory.stock_movement (operation_id, sku, warehouse_id, type,
                on_hand_change, reserved_change, on_hand_after, reserved_after, reason)
            VALUES (:operationId, :sku, :warehouseId, :type, :quantity, 0, :onHand, :reserved, :reason)
            RETURNING *
            """)
        .param("operationId", change.operationId())
        .param("sku", change.sku())
        .param("warehouseId", change.warehouseId())
        .param("type", change.type().name())
        .param("quantity", change.quantity())
        .param("onHand", after.onHand())
        .param("reserved", after.reserved())
        .param("reason", change.reason())
        .query(StockMovement.class)
        .single();
  }

  public Optional<StockMovement> findMovement(UUID operationId) {
    return jdbc.sql("SELECT * FROM inventory.stock_movement WHERE operation_id = :id")
        .param("id", operationId)
        .query(StockMovement.class)
        .optional();
  }

  public List<StockMovement> findLatestMovements(String sku, UUID warehouseId) {
    return jdbc.sql(
            """
            SELECT * FROM inventory.stock_movement
            WHERE sku = :sku AND warehouse_id = :warehouseId
            ORDER BY id DESC
            LIMIT 100
            """)
        .param("sku", sku)
        .param("warehouseId", warehouseId)
        .query(StockMovement.class)
        .list();
  }

  public List<WarehouseStock> findStock(String sku) {
    return jdbc.sql(
            """
            SELECT warehouse.id AS warehouse_id, warehouse.code AS warehouse_code,
                   item.on_hand, item.reserved, item.on_hand - item.reserved AS available
            FROM inventory.stock_item item
            JOIN inventory.warehouse warehouse ON warehouse.id = item.warehouse_id
            WHERE item.sku = :sku
            ORDER BY warehouse.code
            """)
        .param("sku", sku)
        .query(WarehouseStock.class)
        .list();
  }
}
