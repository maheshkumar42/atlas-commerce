package com.atlascommerce.orders;

import static org.assertj.core.api.Assertions.assertThat;

import com.atlascommerce.PaymentSimulatorProcess;
import com.atlascommerce.TestcontainersConfiguration;
import com.atlascommerce.cart.internal.application.CartService;
import com.atlascommerce.orders.internal.application.OrderProcess;
import com.atlascommerce.orders.internal.application.PlaceOrder;
import com.atlascommerce.orders.internal.domain.Address;
import com.atlascommerce.orders.internal.domain.OrderState;
import com.atlascommerce.platform.Money;
import java.math.BigDecimal;
import java.util.Optional;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.util.StringUtils;

/**
 * Crashes the purchase at every possible point, and checks that it still ends correctly.
 *
 * <p>Whatever happens, there are only two good ends: the customer has the order, and we hold the
 * stock and the money once. Or there is no order, and we hold nothing.
 */
@SpringBootTest
@Import({TestcontainersConfiguration.class, Crashes.Configuration.class})
class OrderCrashTests {

  private static final int RANDOM_RUNS = 70;

  private enum Story {
    PAID("tok_approved", 5, false, OrderState.CONFIRMED),
    ANSWER_LOST("tok_lost_response", 5, false, OrderState.CONFIRMED),
    DECLINED("tok_declined", 5, false, OrderState.CANCELLED),
    SOLD_OUT("tok_approved", 1, false, OrderState.REJECTED),
    CANCELLED("tok_approved", 5, true, OrderState.CANCELLED),
    CANCELLED_AND_ANSWER_LOST("tok_void_lost", 5, true, OrderState.CANCELLED),
    /** The payment takes so long that the stock must be reserved a second time. */
    CANCELLED_AFTER_LATE_PAYMENT("tok_lost_response", 5, true, OrderState.CANCELLED);

    private final String token;
    private final int unitsInStock;
    private final boolean cancel;
    private final OrderState end;

    Story(String token, int unitsInStock, boolean cancel, OrderState end) {
      this.token = token;
      this.unitsInStock = unitsInStock;
      this.cancel = cancel;
      this.end = end;
    }
  }

  /** One customer with a cart, and a product that nobody else buys. */
  private record Purchase(Story story, String sku, PlaceOrder request) {}

  @Autowired private OrderProcess process;
  @Autowired private CartService carts;
  @Autowired private JdbcClient jdbc;

  @ParameterizedTest
  @EnumSource
  void endsCorrectlyWhereverItCrashes(Story story) throws Exception {
    int point = 0;
    boolean survived;
    do {
      point++;
      var purchase = prepare(story);
      survived = Crashes.survives(crashAt(point), () -> run(purchase));
      finish(purchase, () -> false);
      check(purchase, story + " with a crash at point " + point);
    } while (!survived);

    // Fails if the crashes stop working, because then the test would prove nothing.
    assertThat(point).as("points where it can crash").isGreaterThan(20);
  }

  @Test
  void endsCorrectlyWhenItCrashesAgainAndAgain() throws Exception {
    int crashes = 0;
    for (int run = 0; run < RANDOM_RUNS; run++) {
      // The same number gives the same crashes, so a failure can be repeated.
      var random = new Random(run);
      BooleanSupplier often = () -> random.nextInt(6) == 0;
      var purchase = prepare(Story.values()[run % Story.values().length]);
      if (!Crashes.survives(often, () -> run(purchase))) {
        crashes++;
      }
      crashes += finish(purchase, often);
      check(purchase, purchase.story() + " in random run " + run);
    }
    assertThat(crashes).isGreaterThan(RANDOM_RUNS);
  }

  private static BooleanSupplier crashAt(int point) {
    var passed = new AtomicInteger();
    return () -> passed.incrementAndGet() == point;
  }

  /** What the customer does. */
  private Void run(Purchase purchase) {
    var order = process.place(purchase.request());
    if (purchase.story() == Story.CANCELLED_AFTER_LATE_PAYMENT) {
      expireReservation(order.id());
      process.place(purchase.request());
    }
    if (purchase.story().cancel) {
      process.cancelOwn(order.customerId(), order.id());
    }
    return null;
  }

  /** What the customer does after an error: cancel at once, or repeat the request. */
  private Void runAgain(Purchase purchase) {
    var id = findOrder(purchase);
    if (id.isEmpty() || !purchase.story().cancel) {
      return run(purchase);
    }
    process.cancelOwn(purchase.request().customerId(), UUID.fromString(id.get()));
    return null;
  }

  /**
   * Continues after the restart, until the order has ended.
   *
   * @return how often it crashed again
   */
  private int finish(Purchase purchase, BooleanSupplier crashNow) throws Exception {
    int crashes = 0;
    for (int attempt = 0; attempt < 25; attempt++) {
      // The last attempts never crash. If the order is still not finished then, it is stuck.
      BooleanSupplier crash = attempt < 20 ? crashNow : () -> false;
      if (!Crashes.survives(crash, () -> runAgain(purchase))) {
        crashes++;
      } else if (state(purchase).equals(purchase.story().end.name())) {
        return crashes;
      }
    }
    throw new AssertionError(purchase.story() + " stays " + state(purchase));
  }

  private void check(Purchase purchase, String situation) {
    boolean bought = purchase.story().end == OrderState.CONFIRMED;
    String id = findOrder(purchase).orElseThrow();

    var money = PaymentSimulatorProcess.recordsOf(id);
    assertThat(StringUtils.countOccurrencesOf(money, "HELD"))
        .as(situation + ": money held")
        .isEqualTo(bought ? 1 : 0);

    // An active reservation of an order that ended is not lost. It expires after 15 minutes.
    assertThat(
            jdbc.sql(
                    """
                    SELECT coalesce(sum(s.reserved), 0) - 2 * (
                        SELECT count(*) FROM inventory.reservation r
                        WHERE r.order_id = :id::uuid AND r.state = 'ACTIVE')
                    FROM inventory.stock_item s WHERE s.sku = :sku
                    """)
                .param("id", id)
                .param("sku", purchase.sku())
                .query(Integer.class)
                .single())
        .as(situation + ": units kept")
        .isEqualTo(bought ? 2 : 0);

    // After a rejection or a declined card, the customer can try again with the same cart.
    if (!purchase.story().cancel) {
      assertThat(carts.get(purchase.request().customerId()).items())
          .as(situation + ": cart")
          .hasSize(bought ? 0 : 1);
    }

    assertThat(
            jdbc.sql(
                    """
                    SELECT type FROM platform.outbox_event
                    WHERE key = ? AND topic = 'atlas.orders' ORDER BY position
                    """)
                .param(id)
                .query(String.class)
                .list())
        .as(situation + ": events")
        .doesNotHaveDuplicates()
        .startsWith("order.placed.v1")
        .endsWith("order." + purchase.story().end.name().toLowerCase() + ".v1");
  }

  private Purchase prepare(Story story) {
    UUID customer = UUID.randomUUID();
    String sku = "SKU-" + UUID.randomUUID().toString().substring(0, 18).toUpperCase();
    addProduct(sku, story.unitsInStock);
    carts.setQuantity(customer, sku, 2);
    var address = new Address("Ana Diaz", "1 Main St", null, "Austin", "TX", "78701", "US");
    return new Purchase(
        story,
        sku,
        new PlaceOrder(
            customer, UUID.randomUUID(), address, story.token, Money.usd(new BigDecimal("49.19"))));
  }

  private void addProduct(String sku, int unitsInStock) {
    UUID id = UUID.randomUUID();
    jdbc.sql(
            """
            WITH category AS (
                INSERT INTO catalog.category VALUES (:id, :sku, 0, now(), now())),
            product AS (
                INSERT INTO catalog.product
                VALUES (:id, :sku, 'Shirt', '', 20, 'USD', :id, true, 0, now(), now())),
            warehouse AS (
                INSERT INTO inventory.warehouse
                VALUES (:id, left(:sku, 20), 'Warehouse', true, 0, now(), now()))
            INSERT INTO inventory.stock_item (sku, warehouse_id, on_hand)
            VALUES (:sku, :id, :units)
            """)
        .param("id", id)
        .param("sku", sku)
        .param("units", unitsInStock)
        .update();
  }

  /** Only an active reservation can expire. */
  private void expireReservation(UUID orderId) {
    jdbc.sql(
            """
            UPDATE inventory.reservation SET expires_at = now() - interval '1 minute'
            WHERE order_id = ? AND state = 'ACTIVE'
            """)
        .param(orderId)
        .update();
  }

  private Optional<String> findOrder(Purchase purchase) {
    return jdbc.sql("SELECT id::text FROM orders.customer_order WHERE customer_id = ?")
        .param(purchase.request().customerId())
        .query(String.class)
        .optional();
  }

  private String state(Purchase purchase) {
    return jdbc.sql("SELECT state FROM orders.customer_order WHERE customer_id = ?")
        .param(purchase.request().customerId())
        .query(String.class)
        .single();
  }
}
