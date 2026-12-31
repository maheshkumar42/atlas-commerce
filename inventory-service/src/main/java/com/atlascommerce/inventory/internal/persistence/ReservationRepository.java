package com.atlascommerce.inventory.internal.persistence;

import com.atlascommerce.inventory.internal.domain.Reservation;
import com.atlascommerce.inventory.internal.domain.ReservationState;
import jakarta.persistence.LockModeType;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;

public interface ReservationRepository extends JpaRepository<Reservation, UUID> {

  /** Loads and locks a reservation, so only one request at a time can change its state. */
  @Lock(LockModeType.PESSIMISTIC_WRITE)
  @Query("SELECT r FROM Reservation r WHERE r.id = :id")
  Optional<Reservation> findAndLock(UUID id);

  /** Only the ID, because a loaded reservation can be out of date before we have the lock. */
  @Query("SELECT r.id FROM Reservation r WHERE r.orderId = :orderId AND r.state IN :states")
  Optional<UUID> findId(UUID orderId, Collection<ReservationState> states);

  Optional<Reservation> findByOrderIdAndStateIn(UUID orderId, Collection<ReservationState> states);

  @Query(
      """
      SELECT r.id FROM Reservation r
      WHERE r.state = ReservationState.ACTIVE AND r.expiresAt <= :now
      ORDER BY r.expiresAt
      """)
  List<UUID> findOverdue(Instant now, Limit limit);
}
