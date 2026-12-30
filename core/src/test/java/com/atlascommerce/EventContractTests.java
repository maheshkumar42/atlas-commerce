package com.atlascommerce;

import static org.assertj.core.api.Assertions.assertThat;

import com.atlascommerce.fulfillment.ShipmentEvent;
import com.atlascommerce.orders.OrderEvent;
import com.atlascommerce.payments.PaymentEvent;
import com.atlascommerce.platform.DomainEvent;
import com.atlascommerce.platform.Money;
import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;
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
 * <p>If a test fails because you added a field, update the file in "contracts/events". After any
 * other change, publish a new version of the event instead.
 */
@JsonTest
class EventContractTests {

  private static final UUID ORDER = UUID.fromString("00000000-0000-0000-0000-000000000001");
  private static final UUID OTHER = UUID.fromString("00000000-0000-0000-0000-000000000002");
  private static final Money AMOUNT = Money.usd(new BigDecimal("49.10"));

  @Autowired private JsonMapper json;

  private static Stream<DomainEvent> events() {
    var line = new OrderEvent.Placed.Line("SKU-1", "Shirt", 2, AMOUNT);
    return Stream.of(
        new OrderEvent.Placed(ORDER, OTHER, List.of(line), AMOUNT),
        new OrderEvent.Confirmed(ORDER, OTHER),
        new OrderEvent.Rejected(ORDER, OTHER, "Why"),
        new OrderEvent.Cancelled(ORDER, OTHER, "Why"),
        new PaymentEvent.Authorized(ORDER, AMOUNT),
        new PaymentEvent.Declined(ORDER, AMOUNT),
        new PaymentEvent.Captured(ORDER, AMOUNT),
        new PaymentEvent.CaptureFailed(ORDER, AMOUNT),
        new PaymentEvent.Voided(ORDER, AMOUNT),
        new PaymentEvent.Refunded(ORDER, OTHER, AMOUNT),
        new ShipmentEvent.Packed(ORDER, OTHER),
        new ShipmentEvent.Shipped(ORDER, OTHER),
        new ShipmentEvent.Delivered(ORDER, OTHER),
        new ShipmentEvent.DeliveryFailed(ORDER, OTHER));
  }

  @ParameterizedTest
  @MethodSource("events")
  void eventsKeepTheirForm(DomainEvent event) {
    var contract = Contracts.event(event.type());

    // As text, so that the order of the fields and the form of the values count too.
    assertThat(json.readTree(json.writeValueAsString(event)).toString())
        .isEqualTo(contract.get("content").toString());
    assertThat(event.topic()).isEqualTo(contract.get("topic").asString());
    assertThat(event.key()).isEqualTo(ORDER);
  }

  @ParameterizedTest
  @MethodSource("events")
  void eventsCanBeReadAgainEvenWithNewFields(DomainEvent event) {
    String newer =
        Contracts.event(event.type())
            .get("content")
            .toString()
            .replaceFirst("\\{", "{\"addedLater\":1,");

    assertThat(json.readValue(newer, event.getClass())).isEqualTo(event);
  }

  @Test
  void everyEventHasAContract() {
    assertThat(events().map(Object::getClass))
        .containsExactlyInAnyOrderElementsOf(
            Stream.of(OrderEvent.class, PaymentEvent.class, ShipmentEvent.class)
                .<Class<?>>flatMap(type -> Stream.of(type.getPermittedSubclasses()))
                .toList());
  }
}
