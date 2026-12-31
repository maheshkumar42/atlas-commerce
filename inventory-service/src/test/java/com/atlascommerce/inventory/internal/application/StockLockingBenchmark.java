package com.atlascommerce.inventory.internal.application;

import static org.assertj.core.api.Assertions.assertThat;

import com.atlascommerce.InventoryServiceTestConfiguration;
import java.util.ArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Compares ways to sell one popular item to many customers at once.
 *
 * <p>Its name keeps it out of the normal build. Run it with {@code ./mvnw test
 * -Dtest=StockLockingBenchmark}.
 */
@SpringBootTest
@Import(InventoryServiceTestConfiguration.class)
class StockLockingBenchmark {

  private static final int BUYERS = 10;
  private static final int REQUESTS = 5_000;
  private static final int STOCK = 4_000;

  private record Item(int available, int version) {}

  @Autowired private JdbcClient jdbc;
  @Autowired private TransactionTemplate transaction;

  private final AtomicInteger retries = new AtomicInteger();

  @Test
  void compare() throws Exception {
    jdbc.sql("CREATE TABLE benchmark (available int NOT NULL, version int NOT NULL)").update();
    jdbc.sql("INSERT INTO benchmark VALUES (0, 0)").update();
    run("warm-up", this::atomicUpdate);

    int unsafeSales = run("no protection", this::noProtection);
    int optimisticSales = run("optimistic", this::optimistic);
    int pessimisticSales = run("pessimistic", this::pessimistic);
    int atomicSales = run("atomic update", this::atomicUpdate);

    assertThat(unsafeSales).isGreaterThan(STOCK);
    assertThat(optimisticSales).isEqualTo(STOCK);
    assertThat(pessimisticSales).isEqualTo(STOCK);
    assertThat(atomicSales).isEqualTo(STOCK);
  }

  /** Reads the stock, decides in Java, then writes the new number. */
  private boolean noProtection() {
    int available = read("").available();
    return available > 0
        && jdbc.sql("UPDATE benchmark SET available = ?").param(available - 1).update() == 1;
  }

  /** Same, but the write succeeds only if nobody changed the row. Otherwise it tries again. */
  private boolean optimistic() {
    while (true) {
      Item item = read("");
      if (item.available() == 0) {
        return false;
      }
      int updated =
          jdbc.sql("UPDATE benchmark SET available = ?, version = version + 1 WHERE version = ?")
              .param(item.available() - 1)
              .param(item.version())
              .update();
      if (updated == 1) {
        return true;
      }
      retries.incrementAndGet();
    }
  }

  /** Locks the row while reading, so everyone else waits. */
  private boolean pessimistic() {
    return transaction.execute(status -> {
      int available = read(" FOR UPDATE").available();
      return available > 0
          && jdbc.sql("UPDATE benchmark SET available = ?").param(available - 1).update() == 1;
    });
  }

  /** Checks and changes the stock in one statement. Atlas uses this. */
  private boolean atomicUpdate() {
    return jdbc.sql("UPDATE benchmark SET available = available - 1 WHERE available > 0").update()
        == 1;
  }

  private Item read(String lock) {
    return jdbc.sql("SELECT available, version FROM benchmark" + lock).query(Item.class).single();
  }

  private int run(String name, BooleanSupplier purchase) throws Exception {
    jdbc.sql("UPDATE benchmark SET available = ?, version = 0").param(STOCK).update();
    retries.set(0);
    long start = System.nanoTime();
    int sales = 0;
    try (var executor = Executors.newFixedThreadPool(BUYERS)) {
      var results = new ArrayList<Future<Boolean>>();
      for (int i = 0; i < REQUESTS; i++) {
        results.add(executor.submit(purchase::getAsBoolean));
      }
      for (var result : results) {
        sales += result.get() ? 1 : 0;
      }
    }
    long millis = (System.nanoTime() - start) / 1_000_000;
    System.out.printf(
        "BENCHMARK %-14s sold %d of %d, %d retries, %d requests/s%n",
        name, sales, STOCK, retries.get(), REQUESTS * 1000L / millis);
    return sales;
  }
}
