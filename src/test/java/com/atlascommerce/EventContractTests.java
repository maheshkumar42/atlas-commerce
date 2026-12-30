package com.atlascommerce;

import static org.assertj.core.api.Assertions.assertThat;

import com.atlascommerce.fulfillment.ShipmentEvent;
import com.atlascommerce.orders.OrderEvent;
import com.atlascommerce.payments.PaymentEvent;
import com.atlascommerce.platform.DomainEvent;
import com.atlascommerce.platform.Money;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.json.JsonTest;
import tools.jackson.databind.json.JsonMapper;

/**
 * Protects everyone who reads our events.
 *
 * <p>If a test fails because you added a field, update it here. After any other change, publish a
 * new version of the event instead.
 */
@JsonTest
class EventContractTests {

  private static final UUID ORDER = UUID.fromString("00000000-0000-0000-0000-000000000001");
  private static final UUID OTHER = UUID.fromString("00000000-0000-0000-0000-000000000002");
  private static final Money AMOUNT = Money.usd(new BigDecimal("49.10"));

  private static final String ORDER_JSON = "\"orderId\":\"" + ORDER + "\"";
  private static final String CUSTOMER_JSON = ORDER_JSON + ",\"customerId\":\"" + OTHER + "\"";
  private static final String AMOUNT_JSON = "{\"amount\":49.10,\"currency\":\"USD\"}";
  private static final String PAYMENT_JSON = "{" + ORDER_JSON + ",\"amount\":" + AMOUNT_JSON + "}";

  @Autowired private JsonMapper json;

  private record Contract(DomainEvent event, String topic, String type, String json) {}

  private static Stream<Contract> contracts() {
    var line = new OrderEvent.Placed.Line("SKU-1", "Shirt", 2, AMOUNT);
    return Stream.of(
        new Contract(
            new OrderEvent.Placed(ORDER, OTHER, List.of(line), AMOUNT),
            "atlas.orders",
            "order.placed.v1",
            "{%s,\"lines\":[{\"sku\":\"SKU-1\",\"name\":\"Shirt\",\"quantity\":2,\"unitPrice\":%s}],\"total\":%s}"
                .formatted(CUSTOMER_JSON, AMOUNT_JSON, AMOUNT_JSON)),
        new Contract(
            new OrderEvent.Confirmed(ORDER, OTHER),
            "atlas.orders",
            "order.confirmed.v1",
            "{" + CUSTOMER_JSON + "}"),
        new Contract(
            new OrderEvent.Rejected(ORDER, OTHER, "Why"),
            "atlas.orders",
            "order.rejected.v1",
            "{" + CUSTOMER_JSON + ",\"reason\":\"Why\"}"),
        new Contract(
            new OrderEvent.Cancelled(ORDER, OTHER, "Why"),
            "atlas.orders",
            "order.cancelled.v1",
            "{" + CUSTOMER_JSON + ",\"reason\":\"Why\"}"),
        payment(new PaymentEvent.Authorized(ORDER, AMOUNT), "payment.authorized.v1"),
        payment(new PaymentEvent.Declined(ORDER, AMOUNT), "payment.declined.v1"),
        payment(new PaymentEvent.Captured(ORDER, AMOUNT), "payment.captured.v1"),
        payment(new PaymentEvent.CaptureFailed(ORDER, AMOUNT), "payment.capture-failed.v1"),
        payment(new PaymentEvent.Voided(ORDER, AMOUNT), "payment.voided.v1"),
        new Contract(
            new PaymentEvent.Refunded(ORDER, OTHER, AMOUNT),
            "atlas.payments",
            "payment.refunded.v1",
            "{%s,\"refundId\":\"%s\",\"amount\":%s}".formatted(ORDER_JSON, OTHER, AMOUNT_JSON)),
        shipment(new ShipmentEvent.Packed(ORDER, OTHER), "shipment.packed.v1"),
        shipment(new ShipmentEvent.Shipped(ORDER, OTHER), "shipment.shipped.v1"),
        shipment(new ShipmentEvent.Delivered(ORDER, OTHER), "shipment.delivered.v1"),
        shipment(new ShipmentEvent.DeliveryFailed(ORDER, OTHER), "shipment.delivery-failed.v1"));
  }

  private static Contract payment(PaymentEvent event, String type) {
    return new Contract(event, "atlas.payments", type, PAYMENT_JSON);
  }

  private static Contract shipment(ShipmentEvent event, String type) {
    return new Contract(
        event, "atlas.shipments", type, "{%s,\"shipmentId\":\"%s\"}".formatted(ORDER_JSON, OTHER));
  }

  @ParameterizedTest
  @MethodSource("contracts")
  void eventsKeepTheirForm(Contract contract) {
    assertThat(json.writeValueAsString(contract.event())).isEqualTo(contract.json());
    assertThat(contract.event().topic()).isEqualTo(contract.topic());
    assertThat(contract.event().type()).isEqualTo(contract.type());
    assertThat(contract.event().key()).isEqualTo(ORDER);
  }

  @ParameterizedTest
  @MethodSource("contracts")
  void eventsCanBeReadAgainEvenWithNewFields(Contract contract) {
    String newer = contract.json().replaceFirst("\\{", "{\"addedLater\":1,");

    assertThat(json.readValue(newer, contract.event().getClass())).isEqualTo(contract.event());
  }

  @Test
  void everyEventHasAContract() {
    Map<Class<?>, Long> tested =
        contracts()
            .collect(Collectors.groupingBy(c -> c.event().getClass(), Collectors.counting()));

    assertThat(tested.keySet())
        .containsExactlyInAnyOrderElementsOf(
            Stream.of(OrderEvent.class, PaymentEvent.class, ShipmentEvent.class)
                .<Class<?>>flatMap(type -> Stream.of(type.getPermittedSubclasses()))
                .toList());
  }
}
