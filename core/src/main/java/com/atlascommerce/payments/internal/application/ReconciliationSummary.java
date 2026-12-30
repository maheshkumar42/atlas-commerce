package com.atlascommerce.payments.internal.application;

import com.atlascommerce.payments.internal.domain.Reconciliation;
import java.time.Instant;
import java.util.UUID;

/** A comparison in a list. */
public record ReconciliationSummary(UUID id, Instant finishedAt, int compared, int discrepancies) {

  static ReconciliationSummary of(Reconciliation result) {
    return new ReconciliationSummary(
        result.getId(), result.getCreatedAt(), result.getCompared(), result.getDiscrepancyCount());
  }
}
