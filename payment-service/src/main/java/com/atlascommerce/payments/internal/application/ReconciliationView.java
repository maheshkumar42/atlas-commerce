package com.atlascommerce.payments.internal.application;

import com.atlascommerce.payments.internal.domain.Discrepancy;
import com.atlascommerce.payments.internal.domain.Reconciliation;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * The result of comparing our payments with the provider's records.
 *
 * @param periodStart only payments that changed after this time were compared
 * @param compared how many payments both sides had
 */
public record ReconciliationView(
    UUID id,
    Instant periodStart,
    Instant finishedAt,
    int compared,
    List<Discrepancy> discrepancies) {

  static ReconciliationView of(Reconciliation result) {
    return new ReconciliationView(
        result.getId(),
        result.getPeriodStart(),
        result.getCreatedAt(),
        result.getCompared(),
        result.getDiscrepancies());
  }
}
