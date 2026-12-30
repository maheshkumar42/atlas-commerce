package com.atlascommerce.inventory.internal.persistence;

import com.atlascommerce.inventory.StockLevel;
import com.atlascommerce.inventory.internal.domain.Reservation;
import com.atlascommerce.inventory.internal.domain.StockChange;
import com.atlascommerce.inventory.internal.domain.StockDiscrepancy;
import com.atlascommerce.inventory.internal.domain.StockMovement;
import java.util.List;
import java.util.Map;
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

  /** Changes both totals, unless that would leave fewer units on hand than are reserved. */
  public Optional<Totals> change(
      UUID warehouseId, String sku, long onHandChange, long reservedChange) {
    return jdbc.sql(
            """
            UPDATE inventory.stock_item
            SET on_hand = on_hand + :onHand, reserved = reserved + :reserved, updated_at = now()
            WHERE sku = :sku AND warehouse_id = :warehouseId
                AND on_hand + :onHand >= reserved + :reserved
            RETURNING on_hand, reserved
            """)
        .param("sku", sku)
        .param("warehouseId", warehouseId)
        .param("onHand", onHandChange)
        .param("reserved", reservedChange)
        .query(Totals.class)
        .optional();
  }

  /** Adds a ledger entry for a manual change. */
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

  /** Adds a ledger entry for a change made by a reservation. */
  public void record(
      Reservation reservation,
      String sku,
      StockMovement.Type type,
      long onHandChange,
      long reservedChange,
      Totals after,
      String reason) {
    jdbc.sql(
            """
            INSERT INTO inventory.stock_movement (reservation_id, sku, warehouse_id, type,
                on_hand_change, reserved_change, on_hand_after, reserved_after, reason)
            VALUES (:reservationId, :sku, :warehouseId, :type, :onHandChange, :reservedChange,
                :onHand, :reserved, :reason)
            """)
        .param("reservationId", reservation.getId())
        .param("sku", sku)
        .param("warehouseId", reservation.getWarehouseId())
        .param("type", type.name())
        .param("onHandChange", onHandChange)
        .param("reservedChange", reservedChange)
        .param("onHand", after.onHand())
        .param("reserved", after.reserved())
        .param("reason", reason)
        .update();
  }

  /** Finds active warehouses that seem to have every item. Stock can still change afterwards. */
  public List<UUID> findWarehousesWith(Map<String, Integer> quantities) {
    return jdbc.sql(
            """
            SELECT warehouse.id
            FROM inventory.warehouse warehouse
            JOIN inventory.stock_item item ON item.warehouse_id = warehouse.id
            JOIN unnest(:skus, :quantities) AS wanted (sku, quantity) ON wanted.sku = item.sku
            WHERE warehouse.active AND item.on_hand - item.reserved >= wanted.quantity
            GROUP BY warehouse.id
            HAVING count(*) = :itemCount
            ORDER BY warehouse.code
            """)
        .param("skus", quantities.keySet().toArray(String[]::new))
        .param("quantities", quantities.values().toArray(Integer[]::new))
        .param("itemCount", quantities.size())
        .query(UUID.class)
        .list();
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

  /** Continues after the previous stock level by its primary key, which is fast on every page. */
  public List<StockLevel> findLevelsAfter(StockLevel previous, int limit) {
    return jdbc.sql(
            """
            SELECT item.sku, item.warehouse_id, warehouse.code AS warehouse_code,
                   warehouse.name AS warehouse_name, item.on_hand, item.reserved
            FROM inventory.stock_item item
            JOIN inventory.warehouse warehouse ON warehouse.id = item.warehouse_id
            WHERE :sku::text IS NULL OR (item.sku, item.warehouse_id) > (:sku, :warehouseId::uuid)
            ORDER BY item.sku, item.warehouse_id
            LIMIT :limit
            """)
        .param("sku", previous == null ? null : previous.sku())
        .param("warehouseId", previous == null ? null : previous.warehouseId())
        .param("limit", limit)
        .query(StockLevel.class)
        .list();
  }

  /** Compares the totals with the ledger and with the reservations that hold stock. */
  public List<StockDiscrepancy> findDiscrepancies() {
    return jdbc.sql(
            """
            WITH ledger AS (
                SELECT sku, warehouse_id, sum(on_hand_change)::bigint AS on_hand,
                       sum(reserved_change)::bigint AS reserved
                FROM inventory.stock_movement
                GROUP BY sku, warehouse_id
            ), held AS (
                SELECT line.sku, reservation.warehouse_id, sum(line.quantity) AS quantity
                FROM inventory.reservation reservation
                JOIN inventory.reservation_item line ON line.reservation_id = reservation.id
                WHERE reservation.state IN ('ACTIVE', 'CONFIRMED')
                GROUP BY line.sku, reservation.warehouse_id
            ), compared AS (
                SELECT item.sku, item.warehouse_id, item.on_hand, item.reserved,
                       coalesce(ledger.on_hand, 0) AS ledger_on_hand,
                       coalesce(ledger.reserved, 0) AS ledger_reserved,
                       coalesce(held.quantity, 0) AS held_by_reservations
                FROM inventory.stock_item item
                LEFT JOIN ledger USING (sku, warehouse_id)
                LEFT JOIN held USING (sku, warehouse_id)
            )
            SELECT * FROM compared
            WHERE on_hand <> ledger_on_hand OR reserved <> ledger_reserved
                OR reserved <> held_by_reservations
            ORDER BY sku, warehouse_id
            LIMIT 100
            """)
        .query(StockDiscrepancy.class)
        .list();
  }

  /** Locks one stock item until the transaction ends. Returns false if it does not exist. */
  public boolean lock(String sku, UUID warehouseId) {
    return jdbc.sql(
            """
            SELECT sku FROM inventory.stock_item
            WHERE sku = :sku AND warehouse_id = :warehouseId
            FOR UPDATE
            """)
        .param("sku", sku)
        .param("warehouseId", warehouseId)
        .query(String.class)
        .optional()
        .isPresent();
  }

  /** Sets the totals to what the ledger says. Lock the stock item first. */
  public void rebuildFromLedger(String sku, UUID warehouseId) {
    jdbc.sql(
            """
            UPDATE inventory.stock_item
            SET on_hand = ledger.on_hand, reserved = ledger.reserved, updated_at = now()
            FROM (
                SELECT coalesce(sum(on_hand_change), 0) AS on_hand,
                       coalesce(sum(reserved_change), 0) AS reserved
                FROM inventory.stock_movement
                WHERE sku = :sku AND warehouse_id = :warehouseId
            ) AS ledger
            WHERE sku = :sku AND warehouse_id = :warehouseId
            """)
        .param("sku", sku)
        .param("warehouseId", warehouseId)
        .update();
  }
}
