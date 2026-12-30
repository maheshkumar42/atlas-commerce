package com.atlascommerce.payments.internal.application;

import com.atlascommerce.payments.internal.persistence.RefundRepository;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Limit;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Background work. Running it on several servers at once is safe. */
@Component
class PaymentJobs {

  private static final Logger log = LoggerFactory.getLogger(PaymentJobs.class);
  private static final int BATCH_SIZE = 100;

  private final RefundRepository refunds;
  private final RefundService refundService;
  private final ReconciliationService reconciliation;

  PaymentJobs(
      RefundRepository refunds, RefundService refundService, ReconciliationService reconciliation) {
    this.refunds = refunds;
    this.refundService = refundService;
    this.reconciliation = reconciliation;
  }

  /** The orders module repeats everything else, because an order waits for the result. */
  @Scheduled(initialDelay = 20, fixedDelay = 15, timeUnit = TimeUnit.SECONDS)
  void finishRefunds() {
    for (UUID id : refunds.findUnfinished(Instant.now(), Limit.of(BATCH_SIZE))) {
      try {
        refundService.resume(id);
      } catch (RuntimeException e) {
        log.error("Could not finish refund {}", id, e);
      }
    }
  }

  @Scheduled(cron = "0 0 4 * * *", zone = "UTC")
  void reconcile() {
    reconciliation.run();
  }
}
