package com.atlascommerce.inventory.internal.web;

import com.atlascommerce.inventory.StockReservation;
import com.atlascommerce.inventory.StockReservations;
import com.atlascommerce.inventory.internal.domain.StockChange;
import com.atlascommerce.platform.Access;
import com.atlascommerce.platform.ConflictException;
import io.swagger.v3.oas.annotations.Hidden;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * For the core, not for people. Every request is safe to repeat. The folder "contracts" describes
 * them.
 */
@Hidden
@RestController
@PreAuthorize(Access.RESERVE_STOCK)
@RequestMapping("/internal/v1")
class InternalReservationController {

  record Item(
      @NotNull @Pattern(regexp = StockChange.SKU_FORMAT) String sku,
      @NotNull @Positive Integer quantity) {}

  record Request(@NotEmpty List<@Valid @NotNull Item> items) {}

  /**
   * Says clearly that something is sold out. An error could also mean something else, and then a
   * customer would lose an order that we could have delivered.
   *
   * @param reservation null if no warehouse has every item
   */
  record Result(boolean held, StockReservation reservation) {}

  /**
   * @param confirmed false if the reservation has already ended
   */
  record Confirmation(boolean confirmed) {}

  private final StockReservations reservations;

  InternalReservationController(StockReservations reservations) {
    this.reservations = reservations;
  }

  @PutMapping("/orders/{orderId}/reservation")
  Result reserve(@PathVariable UUID orderId, @Valid @RequestBody Request request) {
    var quantities =
        request.items().stream().collect(Collectors.toMap(Item::sku, Item::quantity, Integer::sum));
    var reservation = reservations.reserve(orderId, quantities);
    return new Result(reservation.isPresent(), reservation.orElse(null));
  }

  @GetMapping("/reservations/{id}")
  StockReservation get(@PathVariable UUID id) {
    return reservations.get(id);
  }

  @PostMapping("/reservations/{id}/confirmation")
  Confirmation confirm(@PathVariable UUID id) {
    return new Confirmation(reservations.confirm(id));
  }

  @PostMapping("/reservations/{id}/release")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  void release(@PathVariable UUID id) {
    refuseNonsense(() -> reservations.release(id));
  }

  @PostMapping("/reservations/{id}/consumption")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  void consume(@PathVariable UUID id) {
    refuseNonsense(() -> reservations.consume(id));
  }

  /** For example, giving back units that have already left the warehouse. */
  private static void refuseNonsense(Runnable action) {
    try {
      action.run();
    } catch (IllegalStateException e) {
      throw new ConflictException(e.getMessage());
    }
  }
}
