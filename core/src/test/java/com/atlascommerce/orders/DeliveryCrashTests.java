package com.atlascommerce.orders;

import static org.assertj.core.api.Assertions.assertThat;

import com.atlascommerce.PaymentSimulatorProcess;
import com.atlascommerce.TestcontainersConfiguration;
import com.atlascommerce.fulfillment.internal.application.WarehouseWork;
import com.atlascommerce.orders.internal.application.OrderProcess;
import com.atlascommerce.orders.internal.domain.OrderState;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.util.StringUtils;

/**
 * Crashes the way from the confirmed order to the customer at every possible point.
 *
 * <p>A parcel that arrived is paid once, and its units left the stock once. A parcel that never
 * arrived is refunded once. A cancelled order leaves nothing behind, not even in the warehouse.
 */
@SpringBootTest
@Import({TestcontainersConfiguration.class, Crashes.Configuration.class, TestShop.class})
class DeliveryCrashTests {

  private enum Story {
    PAYMENT_ANSWER_LOST("tok_capture_lost", OrderState.DELIVERED),
    PAYMENT_REFUSED_ONCE("tok_capture_declined", OrderState.DELIVERED),
    NEVER_ARRIVED("tok_refund_lost", OrderState.DELIVERY_FAILED),
    CANCELLED_WHILE_PICKING("tok_approved", OrderState.CANCELLED);

    private final String token;
    private final OrderState end;

    Story(String token, OrderState end) {
      this.token = token;
      this.end = end;
    }
  }

  @Autowired private OrderProcess process;
  @Autowired private WarehouseWork warehouse;
  @Autowired private JdbcClient jdbc;
  @Autowired private TestShop shop;

  @ParameterizedTest
  @EnumSource
  void endsCorrectlyWhereverItCrashes(Story story) throws Exception {
    int point = 0;
    boolean survived;
    do {
      point++;
      var passed = new AtomicInteger();
      int crash = point;
      var purchase = shop.prepare(story.token, 5);
      UUID id = process.place(purchase.request()).id();
      survived = Crashes.survives(() -> passed.incrementAndGet() == crash, () -> finish(story, id));
      finish(story, id);
      check(story, id, purchase.sku(), story + " with a crash at point " + point);
    } while (!survived);

    // Fails if the crashes stop working, because then the test would prove nothing.
    assertThat(point).as("points where it can crash").isGreaterThan(20);
  }

  /** Repeats what the job, the warehouse and Kafka do, until nothing is left to do. */
  private Void finish(Story story, UUID id) {
    for (int round = 0; round < 20; round++) {
      if (isFinished(story, id)) {
        return null;
      }
      if (needsJob(id)) {
        process.retry(id);
      }
      work(story, id);
      shop.sendShipmentEvents(id);
    }
    throw new AssertionError(story + " stays " + orderState(id));
  }

  /** Does the next step in the warehouse, if there is one. */
  private void work(Story story, UUID orderId) {
    var found =
        jdbc.sql("SELECT id FROM fulfillment.shipment WHERE order_id = ?")
            .param(orderId)
            .query(UUID.class)
            .optional();
    if (found.isEmpty()) {
      return;
    }
    UUID id = found.get();
    switch (warehouse.get(id).state()) {
      case REQUESTED -> warehouse.startPicking(id, new UUID(0, 1));
      case PICKING -> {
        if (story == Story.CANCELLED_WHILE_PICKING) {
          process.cancelForCustomer(orderId, "Test");
        } else {
          warehouse.pack(id);
        }
      }
      case READY_TO_SHIP -> warehouse.ship(id, "DHL", "TRACK-1");
      case SHIPPED -> {
        if (story == Story.NEVER_ARRIVED) {
          warehouse.failDelivery(id, "Nobody was home.");
        } else {
          warehouse.deliver(id);
        }
      }
      case PACKED, DELIVERED, DELIVERY_FAILED, CANCELLED -> {
        // The warehouse has nothing to do.
      }
    }
  }

  private boolean isFinished(Story story, UUID id) {
    return orderState(id).equals(story.end.name()) && !needsJob(id);
  }

  /** A refused payment has no next attempt, but a manager can retry it. */
  private boolean needsJob(UUID id) {
    return jdbc.sql(
            """
            SELECT next_attempt_at IS NOT NULL OR last_problem IS NOT NULL
            FROM orders.customer_order WHERE id = ?
            """)
        .param(id)
        .query(Boolean.class)
        .single();
  }

  private void check(Story story, UUID id, String sku, String situation) {
    boolean left = story.end != OrderState.CANCELLED;
    assertThat(shipmentState(id)).as(situation + ": shipment").isEqualTo(story.end.name());
    assertThat(
            jdbc.sql("SELECT on_hand || ' ' || reserved FROM inventory.stock_item WHERE sku = ?")
                .param(sku)
                .query(String.class)
                .single())
        .as(situation + ": units on hand and reserved")
        .isEqualTo(left ? "3 0" : "5 0");

    var money = PaymentSimulatorProcess.recordsOf(id.toString());
    assertThat(StringUtils.countOccurrencesOf(money, "\"amount\": 49.19"))
        .as(situation + ": payments")
        .isEqualTo(1);
    assertThat(money).as(situation + ": money").contains(left ? "CAPTURED" : "VOIDED");
    assertThat(refunds(id))
        .as(situation + ": refunds")
        .isEqualTo(story == Story.NEVER_ARRIVED ? List.of("49.19") : List.of());

    assertThat(events(id)).as(situation + ": events").isEqualTo(expectedEvents(story));
  }

  private static List<String> expectedEvents(Story story) {
    return switch (story.end) {
      case DELIVERED ->
          List.of("shipment.packed.v1", "shipment.shipped.v1", "shipment.delivered.v1");
      case DELIVERY_FAILED ->
          List.of("shipment.packed.v1", "shipment.shipped.v1", "shipment.delivery-failed.v1");
      default -> List.of();
    };
  }

  private String orderState(UUID id) {
    return jdbc.sql("SELECT state FROM orders.customer_order WHERE id = ?")
        .param(id)
        .query(String.class)
        .single();
  }

  private String shipmentState(UUID orderId) {
    return jdbc.sql("SELECT state FROM fulfillment.shipment WHERE order_id = ?")
        .param(orderId)
        .query(String.class)
        .single();
  }

  private List<String> refunds(UUID orderId) {
    return jdbc.sql(
            """
            SELECT r.amount::text FROM payments.refund r
            JOIN payments.payment p ON p.id = r.payment_id WHERE p.order_id = ?
            """)
        .param(orderId)
        .query(String.class)
        .list();
  }

  private List<String> events(UUID orderId) {
    return jdbc.sql(
            """
            SELECT type FROM platform.outbox_event
            WHERE topic = 'atlas.shipments' AND key = ? ORDER BY position
            """)
        .param(orderId.toString())
        .query(String.class)
        .list();
  }
}
