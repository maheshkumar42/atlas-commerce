package com.atlascommerce.payments.internal.persistence;

import com.atlascommerce.payments.internal.domain.Reconciliation;
import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface ReconciliationRepository extends JpaRepository<Reconciliation, UUID> {

  /** IDs increase over time, so these are the latest. */
  List<Reconciliation> findTop30ByOrderByIdDesc();
}
