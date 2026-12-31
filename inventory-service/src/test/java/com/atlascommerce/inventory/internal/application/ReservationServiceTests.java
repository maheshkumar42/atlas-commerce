package com.atlascommerce.inventory.internal.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;

import com.atlascommerce.InventoryServiceTestConfiguration;
import com.atlascommerce.inventory.StockReservation;
import com.atlascommerce.inventory.StockReservations;
import com.atlascommerce.inventory.internal.domain.StockChange;
import com.atlascommerce.inventory.internal.persistence.StockRepository.Totals;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.locks.LockSupport;
import java.util.function.IntFunction;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;

@SpringBootTest
@AutoConfigureMockMvc
@Import(InventoryServiceTestConfiguration.class)
class ReservationServiceTests {

  @Autowired private StockReservations reservations;
  @Autowired private StockService stock;
  @Autowired private WarehouseService warehouses;
  @Autowired private StockReconciliation reconciliation;
  @Autowired private InventoryJobs jobs;
  @Autowired private TransactionTemplate transaction;
  @Autowired private JdbcClient jdbc;

  private final String unique = UUID.randomUUID().toString().substring(0, 13).toUpperCase();
  private final String shirt = "SHIRT-" + unique;
  private final String lamp = "LAMP-" + unique;
  private UUID east;

  @BeforeEach
  void createWarehouse() {
    east = createWarehouse("A");
  }

  @AfterEach
  void allNumbersAgree() {
    assertThat(reconciliation.findDiscrepancies())
        .filteredOn(discrepancy -> discrepancy.sku().endsWith(unique))
        .isEmpty();
  }

  @Test
  void holdsStockThenShipsIt() {
    receive(east, shirt, 5);

    var reservation = reserve(Map.of(shirt, 2)).orElseThrow();
    assertThat(totals(east, shirt)).isEqualTo(new Totals(5, 2));
    assertThat(reservations.confirm(reservation.id())).isTrue();
    assertThat(totals(east, shirt)).isEqualTo(new Totals(5, 2));
    reservations.consume(reservation.id());
    reservations.consume(reservation.id());

    assertThat(totals(east, shirt)).isEqualTo(new Totals(3, 0));
    assertThatIllegalStateException().isThrownBy(() -> reservations.release(reservation.id()));
  }

  @Test
  void reservesEverythingOrNothing() {
    receive(east, shirt, 5);
    receive(east, lamp, 1);

    assertThat(reserve(Map.of(shirt, 2, lamp, 2))).isEmpty();
    assertThat(totals(east, shirt)).isEqualTo(new Totals(5, 0));
  }

  @Test
  void usesAWarehouseThatHasEveryItem() {
    UUID west = createWarehouse("B");
    receive(east, shirt, 5);
    receive(west, shirt, 5);
    receive(west, lamp, 5);

    assertThat(reserve(Map.of(shirt, 1, lamp, 1)).orElseThrow().warehouseId()).isEqualTo(west);
    warehouses.deactivate(west);
    assertThat(reserve(Map.of(shirt, 1, lamp, 1))).isEmpty();
  }

  @Test
  void anOrderNeverHoldsStockTwice() throws Exception {
    receive(east, shirt, 1);
    UUID orderId = UUID.randomUUID();

    var results = atTheSameTime(20, i -> () -> reservations.reserve(orderId, Map.of(shirt, 1)));

    assertThat(results).allMatch(Optional::isPresent);
    assertThat(results.stream().distinct()).hasSize(1);
    assertThat(totals(east, shirt)).isEqualTo(new Totals(1, 1));
  }

  @Test
  void anOverdueReservationIsGivenBackAndCannotBeConfirmed() {
    receive(east, shirt, 3);
    var expiredByJob = reserve(Map.of(shirt, 1)).orElseThrow();
    var expiredOnConfirm = reserve(Map.of(shirt, 1)).orElseThrow();
    var confirmedInTime = reserve(Map.of(shirt, 1)).orElseThrow();
    reservations.confirm(confirmedInTime.id());

    makeOverdue(expiredOnConfirm);
    assertThat(reservations.confirm(expiredOnConfirm.id())).isFalse();
    makeOverdue(expiredByJob);
    makeOverdue(confirmedInTime);
    jobs.expireReservations();

    assertThat(reservations.confirm(expiredByJob.id())).isFalse();
    assertThat(reservations.confirm(confirmedInTime.id())).isTrue();
    assertThat(totals(east, shirt)).isEqualTo(new Totals(3, 1));
  }

  @Test
  void anOrderCanReserveAgainAfterItsReservationExpired() {
    receive(east, shirt, 1);
    UUID orderId = UUID.randomUUID();
    var first = reservations.reserve(orderId, Map.of(shirt, 1)).orElseThrow();
    makeOverdue(first);

    var second = reservations.reserve(orderId, Map.of(shirt, 1)).orElseThrow();

    assertThat(second.id()).isNotEqualTo(first.id());
    assertThat(totals(east, shirt)).isEqualTo(new Totals(1, 1));
  }

  @Test
  void oneHundredCustomersCannotBuyTheSameLastItem() throws Exception {
    receive(east, shirt, 1);

    var results = atTheSameTime(100, i -> () -> reserve(Map.of(shirt, 1)));

    assertThat(results).filteredOn(Optional::isPresent).hasSize(1);
    assertThat(totals(east, shirt)).isEqualTo(new Totals(1, 1));
  }

  @Test
  void ordersWithTheSameItemsInADifferentOrderDoNotBlockEachOther() throws Exception {
    receive(east, shirt, 60);
    receive(east, lamp, 60);
    var shirtFirst = new LinkedHashMap<String, Integer>();
    shirtFirst.put(shirt, 1);
    shirtFirst.put(lamp, 1);
    var lampFirst = shirtFirst.reversed();

    var results = atTheSameTime(100, i -> () -> reserve(i % 2 == 0 ? shirtFirst : lampFirst));

    assertThat(results).filteredOn(Optional::isPresent).hasSize(60);
    assertThat(totals(east, shirt)).isEqualTo(new Totals(60, 60));
    assertThat(totals(east, lamp)).isEqualTo(new Totals(60, 60));
  }

  @Test
  void simultaneousCancellationsGiveStockBackOnlyOnce() throws Exception {
    receive(east, shirt, 5);
    var cancelled = reserve(Map.of(shirt, 2)).orElseThrow();
    reserve(Map.of(shirt, 2)).orElseThrow();

    atTheSameTime(
        20,
        i ->
            () -> {
              reservations.release(cancelled.id());
              return true;
            });

    assertThat(totals(east, shirt)).isEqualTo(new Totals(5, 2));
  }

  @Test
  void waitsForAChangeThatHappensAtTheSameTime() throws Exception {
    var order = UUID.randomUUID();
    receive(east, shirt, 5);
    var first = reservations.reserve(order, Map.of(shirt, 1)).orElseThrow();

    try (var executor = Executors.newSingleThreadExecutor()) {
      var second =
          transaction.execute(status -> {
            jdbc.sql("UPDATE inventory.reservation SET version = version + 1 WHERE id = ?")
                .param(first.id())
                .update();
            var waiting = executor.submit(() -> reservations.reserve(order, Map.of(shirt, 1)));
            untilSomeoneWaitsForUs();
            return waiting;
          });
      assertThat(second.get().orElseThrow().id()).isEqualTo(first.id());
    }
  }

  private void untilSomeoneWaitsForUs() {
    for (int i = 0; i < 500; i++) {
      boolean waits =
          jdbc.sql(
                  """
                  SELECT EXISTS (SELECT 1 FROM pg_stat_activity
                      WHERE pg_backend_pid() = ANY (pg_blocking_pids(pid)))
                  """)
              .query(Boolean.class)
              .single();
      if (waits) {
        return;
      }
      LockSupport.parkNanos(10_000_000);
    }
    throw new AssertionError("Nobody waits for the lock");
  }

  @Test
  void refusesToReserveInsideAnotherTransaction() {
    assertThatIllegalStateException()
        .isThrownBy(() -> transaction.executeWithoutResult(status -> reserve(Map.of(shirt, 1))));
  }

  @Test
  void findsWrongTotalsAndRebuildsThemFromTheLedger() {
    receive(east, shirt, 5);
    reserve(Map.of(shirt, 2)).orElseThrow();
    jdbc.sql("UPDATE inventory.stock_item SET on_hand = 9, reserved = 0 WHERE sku = ?")
        .param(shirt)
        .update();

    assertThat(reconciliation.findDiscrepancies())
        .filteredOn(discrepancy -> discrepancy.sku().equals(shirt))
        .singleElement()
        .satisfies(found -> {
          assertThat(found.onHand()).isEqualTo(9);
          assertThat(found.ledgerOnHand()).isEqualTo(5);
          assertThat(found.heldByReservations()).isEqualTo(2);
        });
    reconciliation.rebuild(shirt, east);

    assertThat(totals(east, shirt)).isEqualTo(new Totals(5, 2));
  }

  private UUID createWarehouse(String prefix) {
    return warehouses.create(prefix + "-" + unique, "Warehouse").id();
  }

  private void receive(UUID warehouseId, String sku, int quantity) {
    stock.change(
        new StockChange(
            UUID.randomUUID(), warehouseId, sku, StockChange.Type.RECEIVED, quantity, "Test"));
  }

  private Optional<StockReservation> reserve(Map<String, Integer> quantities) {
    return reservations.reserve(UUID.randomUUID(), quantities);
  }

  private void makeOverdue(StockReservation reservation) {
    jdbc.sql(
            "UPDATE inventory.reservation SET expires_at = now() - interval '1 minute' WHERE id = ?")
        .param(reservation.id())
        .update();
  }

  private Totals totals(UUID warehouseId, String sku) {
    return jdbc.sql(
            "SELECT on_hand, reserved FROM inventory.stock_item WHERE warehouse_id = ? AND sku = ?")
        .param(warehouseId)
        .param(sku)
        .query(Totals.class)
        .single();
  }

  /** Starts every task at the same moment, each in its own thread. */
  private static <T> List<T> atTheSameTime(int count, IntFunction<Callable<T>> tasks)
      throws Exception {
    var start = new CountDownLatch(1);
    try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
      var futures = new ArrayList<Future<T>>();
      for (int i = 0; i < count; i++) {
        Callable<T> task = tasks.apply(i);
        futures.add(
            executor.submit(() -> {
              start.await();
              return task.call();
            }));
      }
      start.countDown();
      var results = new ArrayList<T>();
      for (var future : futures) {
        results.add(future.get());
      }
      return results;
    }
  }
}
