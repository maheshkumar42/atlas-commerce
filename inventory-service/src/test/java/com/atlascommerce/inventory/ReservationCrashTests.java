package com.atlascommerce.inventory;

import static org.assertj.core.api.Assertions.assertThat;

import com.atlascommerce.Crashes;
import com.atlascommerce.InventoryServiceTestConfiguration;
import com.atlascommerce.inventory.internal.application.StockReconciliation;
import com.atlascommerce.inventory.internal.application.StockService;
import com.atlascommerce.inventory.internal.application.WarehouseService;
import com.atlascommerce.inventory.internal.domain.StockChange;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;

/**
 * Crashes the reservation of an order at every possible point. The core then repeats all its
 * requests, and the stock and the ledger are still exact.
 */
@SpringBootTest
@Import({InventoryServiceTestConfiguration.class, ReservationCrashTests.Configuration.class})
class ReservationCrashTests {

  private enum Story {
    SHIPPED("3 0"),
    CANCELLED("5 0");

    private final String unitsAtTheEnd;

    Story(String unitsAtTheEnd) {
      this.unitsAtTheEnd = unitsAtTheEnd;
    }
  }

  @TestConfiguration(proxyBeanMethods = false)
  static class Configuration {

    @Bean
    static BeanPostProcessor crashes() {
      return Crashes.around();
    }
  }

  @Autowired private StockReservations reservations;
  @Autowired private StockReconciliation reconciliation;
  @Autowired private StockService stock;
  @Autowired private WarehouseService warehouses;

  @ParameterizedTest
  @EnumSource
  void movesEveryUnitOnceWhereverItCrashes(Story story) throws Exception {
    int point = 0;
    boolean survived;
    do {
      point++;
      int crash = point;
      var passed = new AtomicInteger();
      var order = UUID.randomUUID();
      String sku = "SKU-" + order.toString().substring(0, 13).toUpperCase();
      UUID warehouse = warehouses.create("W-" + sku.substring(4), "Warehouse").id();
      stock.change(
          new StockChange(UUID.randomUUID(), warehouse, sku, StockChange.Type.RECEIVED, 5, "Test"));

      survived =
          Crashes.survives(() -> passed.incrementAndGet() == crash, () -> run(story, order, sku));
      if (!survived) {
        // The core knows the reservation only if it got the answer. Asking again always works.
        run(story, order, sku);
      }

      String situation = story + " with a crash at point " + point;
      var after = stock.get(sku);
      assertThat(after.onHand() + " " + after.reserved())
          .as(situation)
          .isEqualTo(story.unitsAtTheEnd);
      assertThat(reconciliation.findDiscrepancies())
          .as(situation)
          .filteredOn(wrong -> wrong.sku().equals(sku))
          .isEmpty();
    } while (!survived);

    // Fails if the crashes stop working, because then the test would prove nothing.
    assertThat(point).as("points where it can crash").isGreaterThan(5);
  }

  private Void run(Story story, UUID order, String sku) {
    UUID id = reservations.reserve(order, Map.of(sku, 2)).orElseThrow().id();
    assertThat(reservations.confirm(id)).isTrue();
    if (story == Story.SHIPPED) {
      reservations.consume(id);
    } else {
      reservations.release(id);
    }
    return null;
  }
}
