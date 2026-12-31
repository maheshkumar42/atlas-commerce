package com.atlascommerce.fulfillment.internal.persistence;

import com.atlascommerce.fulfillment.internal.domain.Shipment;
import com.atlascommerce.fulfillment.internal.domain.ShipmentState;
import jakarta.persistence.LockModeType;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;

public interface ShipmentRepository extends JpaRepository<Shipment, UUID> {

  /** Loads and locks a shipment, so only one request at a time can change its state. */
  @Lock(LockModeType.PESSIMISTIC_WRITE)
  @Query("SELECT s FROM Shipment s WHERE s.id = :id")
  Optional<Shipment> findAndLock(UUID id);

  @Lock(LockModeType.PESSIMISTIC_WRITE)
  @Query("SELECT s FROM Shipment s WHERE s.orderId = :orderId")
  Optional<Shipment> findAndLockByOrder(UUID orderId);

  Optional<Shipment> findByOrderId(UUID orderId);

  @Query(
      """
      SELECT s FROM Shipment s
      WHERE (:state IS NULL OR s.state = :state)
          AND (:warehouseId IS NULL OR s.warehouseId = :warehouseId)
      """)
  Page<Shipment> find(ShipmentState state, UUID warehouseId, Pageable pageable);
}
