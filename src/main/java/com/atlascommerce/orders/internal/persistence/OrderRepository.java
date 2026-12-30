package com.atlascommerce.orders.internal.persistence;

import com.atlascommerce.orders.internal.domain.Order;
import com.atlascommerce.orders.internal.domain.OrderState;
import jakarta.persistence.LockModeType;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Limit;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;

public interface OrderRepository extends JpaRepository<Order, UUID> {

  /** Loads and locks an order, so only one request at a time can change its state. */
  @Lock(LockModeType.PESSIMISTIC_WRITE)
  @Query("SELECT o FROM CustomerOrder o WHERE o.id = :id")
  Optional<Order> findAndLock(UUID id);

  Optional<Order> findByCustomerIdAndIdempotencyKey(UUID customerId, UUID idempotencyKey);

  Optional<Order> findByIdAndCustomerId(UUID id, UUID customerId);

  Page<Order> findByCustomerId(UUID customerId, Pageable pageable);

  Page<Order> findByState(OrderState state, Pageable pageable);

  Page<Order> findByLastProblemNotNull(Pageable pageable);

  long countByLastProblemNotNullAndCreatedAtBefore(Instant time);

  /** Finds orders that a crash, an error or an unknown payment left unfinished. */
  @Query(
      """
      SELECT o.id FROM CustomerOrder o
      WHERE o.nextAttemptAt <= :now
          AND o.state IN (
              OrderState.CREATED, OrderState.INVENTORY_RESERVED, OrderState.PAYMENT_AUTHORIZED,
              OrderState.CANCELLING)
      ORDER BY o.nextAttemptAt
      """)
  List<UUID> findUnfinished(Instant now, Limit limit);
}
