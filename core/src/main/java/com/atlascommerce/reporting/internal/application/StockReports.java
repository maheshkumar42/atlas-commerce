package com.atlascommerce.reporting.internal.application;

import com.atlascommerce.inventory.StockLevel;
import com.atlascommerce.inventory.StockLevels;
import com.atlascommerce.platform.PageView;
import com.atlascommerce.platform.UnavailableException;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/**
 * Reports about the stock. They read a copy that is up to 5 minutes old, so they never slow down
 * the orders that change the stock.
 */
@Service
public class StockReports {

  private static final Logger log = LoggerFactory.getLogger(StockReports.class);
  private static final int BATCH_SIZE = 1000;

  public record Item(
      String sku,
      UUID warehouseId,
      String warehouseCode,
      long onHand,
      long reserved,
      long available) {}

  /** All stock of one warehouse. */
  public record Warehouse(
      UUID id, String code, String name, long products, long onHand, long reserved) {}

  /**
   * A product that is almost sold out in all warehouses together.
   *
   * @param soldIn30Days helps to decide whether to order more
   */
  public record LowStock(
      String sku, long onHand, long reserved, long available, long soldIn30Days) {}

  private final StockLevels levels;
  private final JdbcClient jdbc;

  StockReports(StockLevels levels, JdbcClient jdbc) {
    this.levels = levels;
    this.jdbc = jdbc;
  }

  /** Copies the stock in small steps. Doing it on several servers at once is safe. */
  @Scheduled(initialDelay = 10, fixedDelay = 300, timeUnit = TimeUnit.SECONDS)
  void copyStock() {
    try {
      var batch = levels.findNext(null, null, BATCH_SIZE);
      batch.forEach(this::save);
      while (batch.size() == BATCH_SIZE) {
        var last = batch.getLast();
        batch = levels.findNext(last.sku(), last.warehouseId(), BATCH_SIZE);
        batch.forEach(this::save);
      }
    } catch (UnavailableException e) {
      log.warn("The stock reports stay as they are for now: {}", e.getMessage());
    }
  }

  /** Writes only what has changed, because most products do not change in 5 minutes. */
  private void save(StockLevel level) {
    jdbc.sql(
            """
            INSERT INTO reporting.stock AS stock
            VALUES (:sku, :warehouseId, :code, :name, :onHand, :reserved)
            ON CONFLICT (sku, warehouse_id) DO UPDATE
                SET warehouse_code = excluded.warehouse_code,
                    warehouse_name = excluded.warehouse_name,
                    on_hand = excluded.on_hand,
                    reserved = excluded.reserved
                WHERE stock IS DISTINCT FROM excluded
            """)
        .param("sku", level.sku())
        .param("warehouseId", level.warehouseId())
        .param("code", level.warehouseCode())
        .param("name", level.warehouseName())
        .param("onHand", level.onHand())
        .param("reserved", level.reserved())
        .update();
  }

  /**
   * @param warehouseId only this warehouse, or null for all
   */
  public PageView<Item> findItems(UUID warehouseId, int page, int size) {
    var request = PageRequest.of(page, size);
    var items =
        jdbc.sql(
                """
                SELECT sku, warehouse_id, warehouse_code, on_hand, reserved,
                    on_hand - reserved AS available
                FROM reporting.stock
                WHERE :warehouseId::uuid IS NULL OR warehouse_id = :warehouseId
                ORDER BY sku, warehouse_code
                LIMIT :limit OFFSET :offset
                """)
            .param("warehouseId", warehouseId)
            .param("limit", size)
            .param("offset", request.getOffset())
            .query(Item.class)
            .list();
    long total =
        jdbc.sql(
                """
                SELECT count(*) FROM reporting.stock
                WHERE :warehouseId::uuid IS NULL OR warehouse_id = :warehouseId
                """)
            .param("warehouseId", warehouseId)
            .query(Long.class)
            .single();
    return PageView.of(new PageImpl<>(items, request, total));
  }

  public List<Warehouse> findWarehouses() {
    return jdbc.sql(
            """
            SELECT warehouse_id AS id, warehouse_code AS code, warehouse_name AS name,
                count(*) FILTER (WHERE on_hand > 0) AS products,
                sum(on_hand) AS on_hand, sum(reserved) AS reserved
            FROM reporting.stock
            GROUP BY warehouse_id, warehouse_code, warehouse_name
            ORDER BY warehouse_code
            """)
        .query(Warehouse.class)
        .list();
  }

  /** Returns up to 100 products with fewer available units than this, the most urgent first. */
  public List<LowStock> findLowStock(int below) {
    return jdbc.sql(
            """
            WITH sold AS (
                SELECT line.sku, sum(line.quantity) AS quantity
                FROM reporting.sale
                JOIN reporting.sale_line AS line USING (order_id)
                WHERE sale.state = 'CONFIRMED' AND placed_at >= now() - interval '30 days'
                GROUP BY line.sku
            ), stock AS (
                SELECT sku, sum(on_hand) AS on_hand, sum(reserved) AS reserved,
                    sum(on_hand - reserved) AS available
                FROM reporting.stock
                GROUP BY sku
            )
            SELECT stock.*, coalesce(sold.quantity, 0) AS sold_in30_days
            FROM stock LEFT JOIN sold USING (sku)
            WHERE available < :below
            ORDER BY available, sold_in30_days DESC, sku
            LIMIT 100
            """)
        .param("below", below)
        .query(LowStock.class)
        .list();
  }
}
