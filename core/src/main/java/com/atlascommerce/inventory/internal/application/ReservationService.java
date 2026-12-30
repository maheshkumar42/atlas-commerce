package com.atlascommerce.inventory.internal.application;

import com.atlascommerce.inventory.StockReservation;
import com.atlascommerce.inventory.StockReservations;
import com.atlascommerce.inventory.internal.domain.Reservation;
import com.atlascommerce.inventory.internal.domain.ReservationState;
import com.atlascommerce.inventory.internal.domain.StockMovement;
import com.atlascommerce.inventory.internal.persistence.ReservationRepository;
import com.atlascommerce.inventory.internal.persistence.StockRepository;
import com.atlascommerce.platform.NotFoundException;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

@Service
class ReservationService implements StockReservations {

  private static final List<ReservationState> HOLDING =
      List.of(ReservationState.ACTIVE, ReservationState.CONFIRMED, ReservationState.CONSUMED);

  private final ReservationRepository reservations;
  private final StockRepository stock;
  private final TransactionTemplate transaction;

  ReservationService(
      ReservationRepository reservations, StockRepository stock, TransactionTemplate transaction) {
    this.reservations = reservations;
    this.stock = stock;
    this.transaction = transaction;
  }

  /** Each warehouse is tried in its own transaction, so a failed attempt leaves nothing behind. */
  @Override
  public Optional<StockReservation> reserve(UUID orderId, Map<String, Integer> quantities) {
    if (TransactionSynchronizationManager.isActualTransactionActive()) {
      throw new IllegalStateException("Reserve stock outside a database transaction");
    }
    Optional<Reservation> existing = transaction.execute(status -> findUsable(orderId));
    if (existing.isPresent()) {
      return existing.map(ReservationService::view);
    }
    for (UUID warehouseId : stock.findWarehousesWith(quantities)) {
      Optional<Reservation> created =
          transaction.execute(status -> {
            var result = tryReserve(orderId, warehouseId, quantities);
            if (result.isEmpty()) {
              status.setRollbackOnly();
            }
            return result;
          });
      if (created.isPresent()) {
        return created.map(ReservationService::view);
      }
    }
    // The same request may have succeeded at the same time and taken the last units.
    return reservations.findByOrderIdAndStateIn(orderId, HOLDING).map(ReservationService::view);
  }

  @Override
  @Transactional(readOnly = true)
  public StockReservation get(UUID reservationId) {
    return view(reservations.findById(reservationId).orElseThrow(() -> notFound(reservationId)));
  }

  @Override
  @Transactional
  public boolean confirm(UUID reservationId) {
    Reservation reservation = lock(reservationId);
    if (reservation.isOverdue(Instant.now())) {
      expire(reservation);
    }
    if (reservation.getState() == ReservationState.ACTIVE) {
      reservation.moveTo(ReservationState.CONFIRMED);
    }
    return HOLDING.contains(reservation.getState());
  }

  @Override
  @Transactional
  public void release(UUID reservationId) {
    Reservation reservation = lock(reservationId);
    switch (reservation.getState()) {
      case RELEASED, EXPIRED -> {
        // The stock is already available again.
      }
      default -> giveBack(reservation, ReservationState.RELEASED, "Order cancelled");
    }
  }

  @Override
  @Transactional
  public void consume(UUID reservationId) {
    Reservation reservation = lock(reservationId);
    if (reservation.getState() == ReservationState.CONSUMED) {
      return;
    }
    reservation.moveTo(ReservationState.CONSUMED);
    reservation
        .getQuantities()
        .forEach((sku, quantity) ->
            requireChanged(
                change(
                    reservation,
                    sku,
                    StockMovement.Type.CONSUMED,
                    -quantity,
                    -quantity,
                    "Order shipped")));
  }

  List<UUID> findOverdue(int limit) {
    return reservations.findOverdue(Instant.now(), Limit.of(limit));
  }

  /** Does nothing if the reservation was confirmed or released in the meantime. */
  @Transactional
  public void expireIfOverdue(UUID reservationId) {
    Reservation reservation = lock(reservationId);
    if (reservation.isOverdue(Instant.now())) {
      expire(reservation);
    }
  }

  /** Finds the order's reservation. An overdue one is ended first, so the order can try again. */
  private Optional<Reservation> findUsable(UUID orderId) {
    Optional<UUID> id =
        reservations.findByOrderIdAndStateIn(orderId, HOLDING).map(Reservation::getId);
    return id.map(this::lock)
        .filter(reservation -> {
          if (reservation.isOverdue(Instant.now())) {
            expire(reservation);
          }
          return HOLDING.contains(reservation.getState());
        });
  }

  private Optional<Reservation> tryReserve(
      UUID orderId, UUID warehouseId, Map<String, Integer> quantities) {
    stock.lockOperation(orderId);
    var existing = reservations.findByOrderIdAndStateIn(orderId, HOLDING);
    if (existing.isPresent()) {
      return existing;
    }
    var reservation =
        reservations.saveAndFlush(new Reservation(orderId, warehouseId, quantities, Instant.now()));
    for (var item : reservation.getQuantities().entrySet()) {
      boolean reserved =
          change(
              reservation,
              item.getKey(),
              StockMovement.Type.RESERVED,
              0,
              item.getValue(),
              "Order placed");
      if (!reserved) {
        return Optional.empty();
      }
    }
    return Optional.of(reservation);
  }

  private void expire(Reservation reservation) {
    giveBack(reservation, ReservationState.EXPIRED, "Reservation expired");
  }

  private void giveBack(Reservation reservation, ReservationState next, String reason) {
    reservation.moveTo(next);
    reservation
        .getQuantities()
        .forEach((sku, quantity) ->
            requireChanged(
                change(reservation, sku, StockMovement.Type.RELEASED, 0, -quantity, reason)));
  }

  /** Changes the totals and adds the ledger entry. Returns false if there is not enough stock. */
  private boolean change(
      Reservation reservation,
      String sku,
      StockMovement.Type type,
      long onHandChange,
      long reservedChange,
      String reason) {
    var after = stock.change(reservation.getWarehouseId(), sku, onHandChange, reservedChange);
    after.ifPresent(totals ->
        stock.record(reservation, sku, type, onHandChange, reservedChange, totals, reason));
    return after.isPresent();
  }

  private static void requireChanged(boolean changed) {
    if (!changed) {
      throw new IllegalStateException("Reserved stock is missing. Check the stock discrepancies.");
    }
  }

  private Reservation lock(UUID id) {
    return reservations.findAndLock(id).orElseThrow(() -> notFound(id));
  }

  private static NotFoundException notFound(UUID id) {
    return new NotFoundException("Reservation " + id + " does not exist.");
  }

  private static StockReservation view(Reservation reservation) {
    return new StockReservation(
        reservation.getId(),
        reservation.getOrderId(),
        reservation.getWarehouseId(),
        reservation.getExpiresAt());
  }
}
