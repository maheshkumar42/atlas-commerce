package com.atlascommerce.fulfillment;

import static org.assertj.core.api.Assertions.assertThat;

import com.atlascommerce.Crashes;
import com.atlascommerce.FulfillmentServiceTestConfiguration;
import com.atlascommerce.fulfillment.internal.application.WarehouseWork;
import com.atlascommerce.platform.AuditEntry;
import com.atlascommerce.platform.AuditLog;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Crashes the way of a parcel at every possible point. The core and the people in the warehouse
 * then repeat what they did. Every step is saved, published and recorded exactly once.
 */
@SpringBootTest
@Import({FulfillmentServiceTestConfiguration.class, ShipmentCrashTests.Configuration.class})
class ShipmentCrashTests {

  private enum Story {
    DELIVERED("packed", "shipped", "delivered"),
    DELIVERY_FAILED("packed", "shipped", "delivery-failed"),
    CANCELLED("packed");

    private final List<String> events;

    Story(String... events) {
      this.events = List.of(events);
    }
  }

  @TestConfiguration(proxyBeanMethods = false)
  static class Configuration {

    @Bean
    static BeanPostProcessor crashes() {
      return Crashes.around();
    }
  }

  @Autowired private Shipments shipments;
  @Autowired private WarehouseWork warehouse;
  @Autowired private AuditLog audit;
  @Autowired private JdbcClient jdbc;

  @ParameterizedTest
  @EnumSource
  void doesEveryStepOnceWhereverItCrashes(Story story) throws Exception {
    int point = 0;
    boolean survived;
    do {
      point++;
      int crash = point;
      var passed = new AtomicInteger();
      var order = UUID.randomUUID();
      survived = Crashes.survives(() -> passed.incrementAndGet() == crash, () -> run(story, order));
      run(story, order);
      check(story, order, story + " with a crash at point " + point);
    } while (!survived);

    // Fails if the crashes stop working, because then the test would prove nothing.
    assertThat(point).as("points where it can crash").isGreaterThan(8);
  }

  /** Continues where the shipment stands, and first repeats the last step. */
  private Void run(Story story, UUID order) {
    shipments.request(
        new ShipmentRequest(
            order,
            new UUID(0, 3),
            List.of(new ShipmentItem("SKU-1", "Shirt", 2)),
            new DeliveryAddress("Ana Diaz", "1 Main St", null, "Austin", "TX", "78701", "US")));
    UUID id =
        jdbc.sql("SELECT id FROM fulfillment.shipment WHERE order_id = ?")
            .param(order)
            .query(UUID.class)
            .single();
    for (int i = 0; i < 10; i++) {
      switch (warehouse.get(id).state()) {
        case REQUESTED -> warehouse.startPicking(id, new UUID(0, 4));
        case PICKING -> {
          warehouse.startPicking(id, new UUID(0, 4));
          warehouse.pack(id);
        }
        case PACKED -> {
          warehouse.pack(id);
          if (story == Story.CANCELLED) {
            shipments.cancel(order);
          } else {
            shipments.release(order);
          }
        }
        case READY_TO_SHIP -> {
          shipments.release(order);
          warehouse.ship(id, "DHL", "TRACK-1");
        }
        case SHIPPED -> {
          warehouse.ship(id, "DHL", "TRACK-1");
          if (story == Story.DELIVERED) {
            warehouse.deliver(id);
          } else {
            warehouse.failDelivery(id, "Nobody was home.");
          }
        }
        case DELIVERED -> warehouse.deliver(id);
        case DELIVERY_FAILED -> warehouse.failDelivery(id, "Nobody was home.");
        case CANCELLED -> shipments.cancel(order);
      }
    }
    return null;
  }

  private void check(Story story, UUID order, String situation) {
    var tracking = shipments.find(order).orElseThrow();
    assertThat(tracking.state()).as(situation).isEqualTo(story.name());
    assertThat(tracking.updates())
        .as(situation + ": every step once")
        .extracting(ShipmentTracking.Update::state)
        .doesNotHaveDuplicates();
    assertThat(
            jdbc.sql("SELECT type FROM platform.outbox_event WHERE key = ? ORDER BY position")
                .param(order.toString())
                .query(String.class)
                .list())
        .as(situation + ": events")
        .isEqualTo(story.events.stream().map(event -> "shipment." + event + ".v1").toList());
    String id =
        jdbc.sql("SELECT id::text FROM fulfillment.shipment WHERE order_id = ?")
            .param(order)
            .query(String.class)
            .single();
    assertThat(audit.find(null, id, Long.MAX_VALUE).reversed())
        .as(situation + ": audit log")
        .extracting(AuditEntry::action)
        .containsExactlyElementsOf(
            Stream.concat(Stream.of("picking"), story.events.stream())
                .map(action -> "shipment." + action)
                .toList());
  }
}
