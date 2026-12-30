package com.atlascommerce.payments.internal.persistence;

import com.atlascommerce.payments.internal.domain.Refund;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

/** Lock the payment before you change one of its refunds. */
public interface RefundRepository extends JpaRepository<Refund, UUID> {

  Optional<Refund> findByPaymentIdAndIdempotencyKey(UUID paymentId, UUID idempotencyKey);

  List<Refund> findByPaymentIdOrderById(UUID paymentId);

  boolean existsByPaymentIdAndState(UUID paymentId, Refund.State state);

  @Query(
      """
      SELECT coalesce(sum(r.amount), 0) FROM Refund r
      WHERE r.paymentId = :paymentId AND r.state = SUCCEEDED
      """)
  BigDecimal sumSucceeded(UUID paymentId);

  @Query(
      """
      SELECT r.id FROM Refund r
      WHERE r.state = PENDING AND r.nextAttemptAt <= :now
      ORDER BY r.nextAttemptAt
      """)
  List<UUID> findUnfinished(Instant now, Limit limit);
}
