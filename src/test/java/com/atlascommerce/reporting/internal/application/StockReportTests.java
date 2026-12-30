package com.atlascommerce.reporting.internal.application;

import static org.assertj.core.api.Assertions.assertThat;

import com.atlascommerce.TestcontainersConfiguration;
import com.atlascommerce.reporting.internal.application.StockReports.LowStock;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Transactional;

@SpringBootTest
@Import(TestcontainersConfiguration.class)
@Transactional
class StockReportTests {

  @Autowired private StockReports reports;
  @Autowired private JdbcClient jdbc;

  private final UUID east = UUID.randomUUID();
  private final UUID west = UUID.randomUUID();

  @BeforeEach
  void startWithTwoWarehouses() {
    jdbc.sql("DELETE FROM reporting.stock").update();
    addWarehouse(east, "EAST");
    addWarehouse(west, "WEST");
  }

  @Test
  void showsTheStockOfEachWarehouse() {
    addStock("SKU-A", east, 10, 3);
    addStock("SKU-B", east, 5, 0);
    addStock("SKU-C", east, 0, 0);
    addStock("SKU-A", west, 1, 1);

    reports.copyStock();

    assertThat(reports.findWarehouses())
        .filteredOn(warehouse -> warehouse.id().equals(east) || warehouse.id().equals(west))
        .extracting(w -> w.name() + " " + w.products() + " " + w.onHand() + " " + w.reserved())
        .containsExactly("Name of EAST 2 15 3", "Name of WEST 1 1 1");
    var page = reports.findItems(east, 0, 2);
    assertThat(page.items())
        .extracting(item -> item.sku() + " " + item.available())
        .containsExactly("SKU-A 7", "SKU-B 5");
    assertThat(page.totalItems()).isEqualTo(3);
    assertThat(reports.findItems(null, 0, 100).totalItems()).isGreaterThanOrEqualTo(4);
  }

  @Test
  void copiesChangesAndEveryPage() {
    jdbc.sql(
            """
            INSERT INTO inventory.stock_item (sku, warehouse_id, on_hand)
            SELECT 'SKU-' || number, :id, 1 FROM generate_series(1, 2500) AS number
            """)
        .param("id", east)
        .update();
    reports.copyStock();
    assertThat(reports.findItems(east, 0, 1).totalItems()).isEqualTo(2500);

    jdbc.sql("UPDATE inventory.stock_item SET on_hand = 7 WHERE warehouse_id = ? AND sku = 'SKU-9'")
        .param(east)
        .update();
    reports.copyStock();

    assertThat(reports.findWarehouses())
        .filteredOn(warehouse -> warehouse.id().equals(east))
        .singleElement()
        .satisfies(warehouse -> assertThat(warehouse.onHand()).isEqualTo(2506));
  }

  @Test
  void warnsAboutProductsThatAreAlmostSoldOut() {
    addStock("SKU-LOW", east, 4, 3);
    addStock("SKU-LOW", west, 1, 0);
    addStock("SKU-ELSEWHERE", east, 0, 0);
    addStock("SKU-ELSEWHERE", west, 50, 0);
    addStock("SKU-LIMIT", east, 3, 0);
    addSale("SKU-LOW", "CONFIRMED", 1, 6);
    addSale("SKU-LOW", "CONFIRMED", 31, 100);
    addSale("SKU-LOW", "CANCELLED", 1, 100);

    reports.copyStock();

    assertThat(reports.findLowStock(3))
        .filteredOn(item -> item.sku().startsWith("SKU-L") || item.sku().equals("SKU-ELSEWHERE"))
        .containsExactly(new LowStock("SKU-LOW", 5, 3, 2, 6));
  }

  private void addWarehouse(UUID id, String name) {
    jdbc.sql(
            """
            INSERT INTO inventory.warehouse
            VALUES (:id, :code, 'Name of ' || :name, true, 0, now(), now())
            """)
        .param("id", id)
        .param("code", name + "-" + id.toString().substring(0, 8))
        .param("name", name)
        .update();
  }

  private void addStock(String sku, UUID warehouse, int onHand, int reserved) {
    jdbc.sql("INSERT INTO inventory.stock_item VALUES (?, ?, ?, ?)")
        .params(sku, warehouse, onHand, reserved)
        .update();
  }

  private void addSale(String sku, String state, int daysAgo, int quantity) {
    jdbc.sql(
            """
            WITH sale AS (
                INSERT INTO reporting.sale (order_id, placed_at, state)
                VALUES (:id, now() - :days * interval '1 day', :state))
            INSERT INTO reporting.sale_line VALUES (:id, 0, :sku, 'Shirt', :quantity, 1)
            """)
        .param("id", UUID.randomUUID())
        .param("days", daysAgo)
        .param("state", state)
        .param("sku", sku)
        .param("quantity", quantity)
        .update();
  }
}
