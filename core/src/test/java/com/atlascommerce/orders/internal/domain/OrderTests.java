package com.atlascommerce.orders.internal.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;

import com.atlascommerce.platform.ConflictException;
import com.atlascommerce.platform.Money;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;

class OrderTests {

  private static final Instant NOW = Instant.parse("2026-06-01T12:00:00Z");
  private static final Address ADDRESS =
      new Address("Ana Diaz", "1 Main St", null, "Austin", "TX", "78701", "US");

  @ParameterizedTest
  @CsvSource({
    "CREATED,             INVENTORY_RESERVED REJECTED CANCELLING",
    "INVENTORY_RESERVED,  PAYMENT_AUTHORIZED CANCELLING",
    "PAYMENT_AUTHORIZED,  CONFIRMED CANCELLING",
    "CONFIRMED,           FULFILLMENT_PENDING CANCELLING",
    "FULFILLMENT_PENDING, READY_TO_SHIP CANCELLING",
    "READY_TO_SHIP,       SHIPPED CANCELLING",
    "SHIPPED,             DELIVERED DELIVERY_FAILED",
    "CANCELLING,          CANCELLED",
    "DELIVERED,           ''",
    "DELIVERY_FAILED,     ''",
    "CANCELLED,           ''",
    "REJECTED,            ''",
  })
  void allowsOnlyTheDocumentedChanges(OrderState state, String allowed) {
    for (OrderState next : OrderState.values()) {
      assertThat(state.canBecome(next))
          .as("%s to %s", state, next)
          .isEqualTo(List.of(allowed.split(" ")).contains(next.name()));
    }
  }

  @ParameterizedTest
  @EnumSource(
      names = {
        "CREATED",
        "INVENTORY_RESERVED",
        "PAYMENT_AUTHORIZED",
        "CONFIRMED",
        "FULFILLMENT_PENDING"
      })
  void canBeCancelledUntilThePaymentIsTaken(OrderState state) {
    assertThat(state.canBeCancelled()).isTrue();
    assertThat(OrderState.READY_TO_SHIP.canBeCancelled()).isFalse();
    assertThat(OrderState.SHIPPED.canBeCancelled()).isFalse();
  }

  @Test
  void remembersEveryStep() {
    var order = order();
    order.stockReserved(UUID.randomUUID(), NOW);

    assertThat(order.startCancelling("Changed my mind")).isTrue();
    assertThat(order.startCancelling("Again")).isFalse();
    order.finishCancelling();

    assertThat(order.getHistory())
        .extracting(StateChange::state)
        .containsExactly(
            OrderState.CREATED,
            OrderState.INVENTORY_RESERVED,
            OrderState.CANCELLING,
            OrderState.CANCELLED);
    assertThat(order.getHistory().get(2).reason()).isEqualTo("Changed my mind");
  }

  @Test
  void refusesWrongChanges() {
    var rejected = order();
    rejected.reject("No stock");

    assertThatExceptionOfType(ConflictException.class)
        .isThrownBy(() -> rejected.startCancelling("Too late"));
    assertThatIllegalStateException()
        .isThrownBy(() -> rejected.stockReserved(UUID.randomUUID(), NOW));
  }

  @Test
  void keepsThePaymentTokenOnlyUntilThePaymentHasAResult() {
    var paid = order();
    paid.stockReserved(UUID.randomUUID(), NOW);
    assertThat(paid.getPaymentToken()).isEqualTo("tok_approved");
    paid.paymentAuthorized();
    assertThat(paid.getPaymentToken()).isNull();

    var cancelled = order();
    cancelled.startCancelling(null);
    assertThat(cancelled.getPaymentToken()).isNull();
  }

  @Test
  void waitsLongerTheLongerItIsStuck() {
    var order = order();
    Instant now = order.getHistory().getLast().changedAt().plus(Duration.ofMinutes(30));

    order.planNextAttempt(now);

    assertThat(order.getNextAttemptAt()).isEqualTo(now.plus(Duration.ofMinutes(15)));
  }

  @Test
  void anOldRefusalDoesNotStopANewAttempt() {
    var order = packedOrder();
    var first = order.getCaptureAttempt();
    assertThatExceptionOfType(ConflictException.class)
        .isThrownBy(() -> order.startCancelling(null));

    order.captureRefused(first);
    assertThat(order.getNextAttemptAt()).isNull();
    assertThat(order.getLastProblem()).isNotNull();

    order.retryCapture();
    order.captureRefused(first);
    assertThat(order.getCaptureAttempt()).isNotNull().isNotEqualTo(first);
    assertThat(order.getNextAttemptAt()).isNotNull();
    assertThat(order.getLastProblem()).isNull();
  }

  @Test
  void aRefusedOrderCanBeCancelled() {
    var order = packedOrder();
    order.captureRefused(order.getCaptureAttempt());

    assertThat(order.startCancelling(null)).isTrue();
    order.packed();
    assertThat(order.getState()).isEqualTo(OrderState.CANCELLING);
  }

  @Test
  void followsTheShipmentEvenIfAnEventIsLate() {
    var order = packedOrder();
    order.delivered();
    order.shipped();

    assertThat(order.getState()).isEqualTo(OrderState.DELIVERED);
    assertThat(order.getHistory())
        .extracting(StateChange::state)
        .endsWith(OrderState.READY_TO_SHIP, OrderState.SHIPPED, OrderState.DELIVERED);
  }

  /** The warehouse packed it before we saved that we asked for it. */
  private static Order packedOrder() {
    var order = order();
    order.stockReserved(UUID.randomUUID(), NOW);
    order.paymentAuthorized();
    order.confirm();
    order.packed();
    return order;
  }

  @Test
  void remembersAProblemUntilTheOrderContinues() {
    var order = order();
    order.attemptFailed("Down");
    assertThat(order.getLastProblem()).isEqualTo("Down");

    order.stockReserved(UUID.randomUUID(), NOW);
    assertThat(order.getLastProblem()).isNull();

    order.startCancelling(null);
    order.finishCancelling();
    order.attemptFailed("An older attempt that ended later");
    assertThat(order.getLastProblem()).isNull();
  }

  @Test
  void recognizesARepeatedRequest() {
    var order = order();
    var sameAddress = new Address(" Ana Diaz ", "1 Main St", "", "Austin", "TX", "78701", "US");
    var otherAddress = new Address("Ana Diaz", "2 Main St", null, "Austin", "TX", "78701", "US");

    assertThat(order.matches(sameAddress, usd("16.79"))).isTrue();
    assertThat(order.matches(otherAddress, usd("16.79"))).isFalse();
    assertThat(order.matches(sameAddress, usd("16.80"))).isFalse();
  }

  @Test
  void keepsAddressesOutOfTheLogs() {
    assertThat(ADDRESS.toString()).doesNotContain("Ana", "Main", "78701");
  }

  private static Order order() {
    return new Order(
        UUID.randomUUID(),
        UUID.randomUUID(),
        UUID.randomUUID(),
        List.of(new OrderLine("SKU-1", "Shirt", new BigDecimal("10.00"), 1)),
        new Amounts(
            new BigDecimal("10.00"),
            BigDecimal.ZERO,
            new BigDecimal("0.80"),
            new BigDecimal("5.99"),
            new BigDecimal("16.79")),
        null,
        ADDRESS,
        "tok_approved");
  }

  private static Money usd(String amount) {
    return Money.usd(new BigDecimal(amount));
  }
}
