package com.atlascommerce.orders.internal.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

import com.atlascommerce.PaymentSimulatorProcess;
import com.atlascommerce.TestcontainersConfiguration;
import com.atlascommerce.fulfillment.ShipmentTracking;
import com.atlascommerce.fulfillment.Shipments;
import com.atlascommerce.fulfillment.internal.application.WarehouseWork;
import com.atlascommerce.orders.TestShop;
import com.atlascommerce.orders.internal.domain.OrderState;
import com.atlascommerce.orders.internal.persistence.OrderRepository;
import com.atlascommerce.payments.Payments;
import com.atlascommerce.platform.ConflictException;
import com.atlascommerce.platform.NotFoundException;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.domain.Limit;
import org.springframework.jdbc.core.simple.JdbcClient;

/** From the confirmed order to the customer's door, and what can go wrong on the way. */
@SpringBootTest
@Import({TestcontainersConfiguration.class, TestShop.class})
class DeliveryTests {

  private static final UUID PICKER = UUID.randomUUID();

  @Autowired private OrderProcess process;
  @Autowired private OrderQueries queries;
  @Autowired private OrderRepository orders;
  @Autowired private Shipments shipments;
  @Autowired private Payments payments;
  @Autowired private WarehouseWork warehouse;
  @Autowired private TestShop shop;
  @Autowired private JdbcClient jdbc;

  private TestShop.Purchase purchase;
  private UUID id;

  @Test
  void anOrderReachesTheCustomer() {
    place("tok_approved");
    assertThat(isWaitingForJob()).isTrue();
    assertThatExceptionOfType(NotFoundException.class)
        .isThrownBy(() -> queries.getOwnShipment(customer(), id));

    process.resume(id);
    assertThat(state()).isEqualTo(OrderState.FULFILLMENT_PENDING);
    assertThat(isWaitingForJob()).isFalse();
    var parcel = warehouse.get(shipment());
    assertThat(parcel.address().city()).isEqualTo("Austin");
    assertThat(parcel.items())
        .singleElement()
        .satisfies(item -> {
          assertThat(item.sku()).isEqualTo(purchase.sku());
          assertThat(item.quantity()).isEqualTo(2);
        });

    pack();
    assertThat(state()).isEqualTo(OrderState.READY_TO_SHIP);
    assertThatExceptionOfType(ConflictException.class).isThrownBy(this::ship);
    assertThatExceptionOfType(ConflictException.class)
        .isThrownBy(() -> process.cancelOwn(customer(), id));

    process.resume(id);
    assertThat(money()).contains("CAPTURED");
    assertThat(isWaitingForJob()).isFalse();
    assertThat(stock()).isEqualTo("5 2");

    ship();
    process.resume(id);
    assertThat(state()).isEqualTo(OrderState.SHIPPED);
    assertThat(stock()).isEqualTo("3 0");

    warehouse.deliver(shipment());
    shop.sendShipmentEvents(id);
    assertThat(state()).isEqualTo(OrderState.DELIVERED);
    var tracking = queries.getOwnShipment(customer(), id);
    assertThat(tracking.carrier()).isEqualTo("DHL");
    assertThat(tracking.updates())
        .extracting(ShipmentTracking.Update::state)
        .containsExactly("REQUESTED", "PICKING", "PACKED", "READY_TO_SHIP", "SHIPPED", "DELIVERED");
  }

  @Test
  void customersSeeOnlyTheirOwnParcels() {
    place("tok_approved");
    process.resume(id);

    assertThatExceptionOfType(NotFoundException.class)
        .isThrownBy(() -> queries.getOwnShipment(UUID.randomUUID(), id));
  }

  @Test
  void repeatingTheRequestDoesNotStartTheShipment() {
    place("tok_approved");

    assertThat(process.place(purchase.request()).state()).isEqualTo(OrderState.CONFIRMED);
  }

  @Test
  void aParcelWaitsUntilTheProviderAnswers() {
    place("tok_capture_lost");
    process.resume(id);
    pack();

    process.resume(id);
    assertThat(problem()).isEqualTo("The payment provider did not answer.");
    assertThatExceptionOfType(ConflictException.class).isThrownBy(this::ship);

    process.resume(id);
    assertThat(problem()).isNull();
    ship();
    assertThat(state()).isEqualTo(OrderState.SHIPPED);
  }

  @Test
  void aManagerRetriesARefusedPayment() {
    place("tok_capture_declined");
    process.resume(id);
    pack();
    process.resume(id);
    assertThat(problem()).isEqualTo("The payment provider refused to take the money.");
    assertThat(isWaitingForJob()).isFalse();

    process.retry(id);

    assertThat(problem()).isNull();
    ship();
    assertThat(money()).containsOnlyOnce("CAPTURED");
  }

  @Test
  void aCrashAfterARefusalDoesNotStartANewAttempt() {
    place("tok_capture_declined");
    process.resume(id);
    pack();
    payments.capture(id, orders.findById(id).orElseThrow().getCaptureAttempt());

    process.resume(id);

    assertThat(problem()).isEqualTo("The payment provider refused to take the money.");
    assertThat(money()).doesNotContain("CAPTURED");
  }

  @Test
  void aRefusedPaymentCanBeCancelled() {
    place("tok_capture_declined");
    process.resume(id);
    pack();
    process.resume(id);

    assertThat(process.cancelForCustomer(id, "Test").state()).isEqualTo(OrderState.CANCELLED);

    assertThat(money()).contains("VOIDED");
    assertThat(stock()).isEqualTo("5 0");
    assertThatExceptionOfType(ConflictException.class).isThrownBy(this::ship);
  }

  @Test
  void cancellingStopsTheWarehouse() {
    place("tok_approved");
    process.resume(id);
    warehouse.startPicking(shipment(), PICKER);

    process.cancelOwn(customer(), id);

    assertThat(state()).isEqualTo(OrderState.CANCELLED);
    assertThatExceptionOfType(ConflictException.class).isThrownBy(() -> warehouse.pack(shipment()));
  }

  @Test
  void cancellingWinsWhenTheParcelWasPackedAtTheSameMoment() {
    place("tok_approved");
    process.resume(id);
    warehouse.startPicking(shipment(), PICKER);
    warehouse.pack(shipment());

    process.cancelOwn(customer(), id);
    shop.sendShipmentEvents(id);

    assertThat(state()).isEqualTo(OrderState.CANCELLED);
    assertThat(shipments.find(id).orElseThrow().state()).isEqualTo("CANCELLED");
    assertThat(money()).contains("VOIDED");
  }

  @Test
  void aFailedDeliveryReturnsTheMoney() {
    place("tok_approved");
    process.resume(id);
    pack();
    process.resume(id);
    ship();
    warehouse.failDelivery(shipment(), "Nobody was home.");
    shop.sendShipmentEvents(id);

    process.resume(id);
    process.retry(id);

    assertThat(state()).isEqualTo(OrderState.DELIVERY_FAILED);
    assertThat(stock()).isEqualTo("3 0");
    assertThat(
            jdbc.sql("SELECT state FROM payments.payment WHERE order_id = ?")
                .param(id)
                .query(String.class)
                .single())
        .isEqualTo("REFUNDED");
    assertThat(queries.getOwnShipment(customer(), id).updates().getLast().note())
        .isEqualTo("Nobody was home.");
  }

  private void place(String token) {
    purchase = shop.prepare(token, 5);
    var order = process.place(purchase.request());
    id = order.id();
    assertThat(order.state()).isEqualTo(OrderState.CONFIRMED);
  }

  private void pack() {
    warehouse.startPicking(shipment(), PICKER);
    warehouse.pack(shipment());
    shop.sendShipmentEvents(id);
  }

  private void ship() {
    warehouse.ship(shipment(), "DHL", "TRACK-1");
    shop.sendShipmentEvents(id);
  }

  private UUID customer() {
    return purchase.request().customerId();
  }

  private UUID shipment() {
    return jdbc.sql("SELECT id FROM fulfillment.shipment WHERE order_id = ?")
        .param(id)
        .query(UUID.class)
        .single();
  }

  private OrderState state() {
    return queries.get(id).state();
  }

  private String problem() {
    return orders.findById(id).orElseThrow().getLastProblem();
  }

  private boolean isWaitingForJob() {
    return orders.findUnfinished(Instant.now().plusSeconds(3600), Limit.unlimited()).contains(id);
  }

  private String money() {
    return PaymentSimulatorProcess.recordsOf(id.toString());
  }

  /** Units on hand, and units reserved. */
  private String stock() {
    return jdbc.sql("SELECT on_hand || ' ' || reserved FROM inventory.stock_item WHERE sku = ?")
        .param(purchase.sku())
        .query(String.class)
        .single();
  }
}
