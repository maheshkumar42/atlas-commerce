package com.atlascommerce.inventory.internal.domain;

import static com.atlascommerce.inventory.internal.domain.ReservationState.ACTIVE;
import static com.atlascommerce.inventory.internal.domain.ReservationState.CONFIRMED;
import static com.atlascommerce.inventory.internal.domain.ReservationState.CONSUMED;
import static com.atlascommerce.inventory.internal.domain.ReservationState.EXPIRED;
import static com.atlascommerce.inventory.internal.domain.ReservationState.RELEASED;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class ReservationTests {

  private static final Instant NOW = Instant.parse("2026-01-01T12:00:00Z");

  @Test
  void allowsOnlyTheDocumentedStateChanges() {
    var allowed =
        Map.of(
            ACTIVE, List.of(CONFIRMED, RELEASED, EXPIRED),
            CONFIRMED, List.of(RELEASED, CONSUMED),
            RELEASED, List.<ReservationState>of(),
            EXPIRED, List.<ReservationState>of(),
            CONSUMED, List.<ReservationState>of());

    for (var from : ReservationState.values()) {
      for (var to : ReservationState.values()) {
        assertThat(from.canBecome(to))
            .as("%s to %s", from, to)
            .isEqualTo(allowed.get(from).contains(to));
      }
    }
  }

  @Test
  void rejectsAStateChangeThatIsNotAllowed() {
    var reservation = reservation(Map.of("SKU-1", 1));

    assertThatIllegalStateException().isThrownBy(() -> reservation.moveTo(CONSUMED));
    assertThat(reservation.getState()).isEqualTo(ACTIVE);
  }

  @Test
  void isOverdueAfterExactlyFifteenMinutesUnlessConfirmed() {
    var reservation = reservation(Map.of("SKU-1", 1));
    Instant limit = NOW.plusSeconds(15 * 60);

    assertThat(reservation.isOverdue(limit.minusMillis(1))).isFalse();
    assertThat(reservation.isOverdue(limit)).isTrue();
    reservation.moveTo(CONFIRMED);
    assertThat(reservation.isOverdue(limit)).isFalse();
  }

  @Test
  void needsItemsWithPositiveQuantities() {
    assertThatIllegalArgumentException().isThrownBy(() -> reservation(Map.of()));
    assertThatIllegalArgumentException().isThrownBy(() -> reservation(Map.of("SKU-1", 0)));
  }

  private static Reservation reservation(Map<String, Integer> quantities) {
    return new Reservation(UUID.randomUUID(), UUID.randomUUID(), quantities, NOW);
  }
}
