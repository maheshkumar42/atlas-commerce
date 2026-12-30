package com.atlascommerce.payments.internal.persistence;

import com.atlascommerce.payments.internal.domain.Payment;
import com.atlascommerce.payments.internal.domain.PaymentState;
import jakarta.persistence.LockModeType;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;

public interface PaymentRepository extends JpaRepository<Payment, UUID> {

  /** Loads and locks a payment, so only one request at a time can change its state. */
  @Lock(LockModeType.PESSIMISTIC_WRITE)
  @Query("SELECT p FROM Payment p WHERE p.orderId = :orderId")
  Optional<Payment> findAndLock(UUID orderId);

  @Lock(LockModeType.PESSIMISTIC_WRITE)
  @Query(
      """
      SELECT p FROM Payment p
      WHERE p.id = (SELECT r.paymentId FROM Refund r WHERE r.id = :refundId)
      """)
  Optional<Payment> findAndLockByRefund(UUID refundId);

  Optional<Payment> findByOrderId(UUID orderId);

  Page<Payment> findByState(PaymentState state, Pageable pageable);

  List<Payment> findByAuthorizationIdIn(Collection<String> authorizationIds);

  /** Finds the payments that the provider must also have changed in this period. */
  @Query(
      """
      SELECT p FROM Payment p
      WHERE p.authorizationId IS NOT NULL AND p.updatedAt >= :from AND p.updatedAt < :until
      """)
  List<Payment> findChangedBetween(Instant from, Instant until);

  /** Finds payments with a request or a refund that has had no result for too long. */
  @Query(
      """
      SELECT p FROM Payment p
      WHERE EXISTS (
              SELECT 1 FROM p.operations o
              WHERE o.result = PENDING AND o.startedAt < :since)
          OR EXISTS (
              SELECT 1 FROM Refund r
              WHERE r.paymentId = p.id AND r.state = PENDING AND r.createdAt < :since)
      """)
  List<Payment> findUnresolved(Instant since);
}
