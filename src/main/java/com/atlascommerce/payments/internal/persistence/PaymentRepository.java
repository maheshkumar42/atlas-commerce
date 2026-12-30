package com.atlascommerce.payments.internal.persistence;

import com.atlascommerce.payments.internal.domain.Payment;
import jakarta.persistence.LockModeType;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;

public interface PaymentRepository extends JpaRepository<Payment, UUID> {

  /** Loads and locks a payment, so only one request at a time can change its state. */
  @Lock(LockModeType.PESSIMISTIC_WRITE)
  @Query("SELECT p FROM Payment p WHERE p.orderId = :orderId")
  Optional<Payment> findAndLock(UUID orderId);
}
