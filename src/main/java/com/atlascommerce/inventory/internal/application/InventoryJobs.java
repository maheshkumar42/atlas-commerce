package com.atlascommerce.inventory.internal.application;

import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Background work. Running it on several servers at once is safe. */
@Component
class InventoryJobs {

  private static final Logger log = LoggerFactory.getLogger(InventoryJobs.class);
  private static final int BATCH_SIZE = 500;

  private final ReservationService reservations;
  private final StockReconciliation reconciliation;

  InventoryJobs(ReservationService reservations, StockReconciliation reconciliation) {
    this.reservations = reservations;
    this.reconciliation = reconciliation;
  }

  /** Each reservation has its own transaction, so one failure does not stop the others. */
  @Scheduled(initialDelay = 10, fixedDelay = 10, timeUnit = TimeUnit.SECONDS)
  void expireReservations() {
    for (UUID id : reservations.findOverdue(BATCH_SIZE)) {
      try {
        reservations.expireIfOverdue(id);
      } catch (RuntimeException e) {
        log.error("Could not expire reservation {}", id, e);
      }
    }
  }

  /** Reports problems but never repairs them, because the cause must be understood first. */
  @Scheduled(cron = "0 0 3 * * *", zone = "UTC")
  void reportDiscrepancies() {
    var discrepancies = reconciliation.findDiscrepancies();
    if (!discrepancies.isEmpty()) {
      log.error("Stock numbers do not agree: {}", discrepancies);
    }
  }
}
