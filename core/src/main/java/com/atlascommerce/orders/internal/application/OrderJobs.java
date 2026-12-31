package com.atlascommerce.orders.internal.application;

import com.atlascommerce.orders.internal.persistence.OrderRepository;
import com.atlascommerce.platform.UnavailableException;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Limit;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Background work. Running it on several servers at once is safe. */
@Component
class OrderJobs {

  private static final Logger log = LoggerFactory.getLogger(OrderJobs.class);
  private static final int BATCH_SIZE = 100;

  /** After this time, a short outage is no longer the likely reason. */
  private static final Duration LONG = Duration.ofHours(1);

  private final OrderRepository orders;
  private final OrderProcess process;

  OrderJobs(OrderRepository orders, OrderProcess process) {
    this.orders = orders;
    this.process = process;
  }

  @Scheduled(initialDelay = 5, fixedDelay = 5, timeUnit = TimeUnit.SECONDS)
  void finishOrders() {
    List<UUID> due;
    do {
      due = orders.findUnfinished(Instant.now(), Limit.of(BATCH_SIZE));
    } while (finishAll(due) && due.size() == BATCH_SIZE);
  }

  /** Returns false after an error, so that a broken database does not cause an endless loop. */
  private boolean finishAll(List<UUID> due) {
    boolean worked = true;
    for (UUID id : due) {
      try {
        process.resumeIfDue(id);
      } catch (UnavailableException e) {
        log.warn("Order {} has to wait: {}", id, e.getMessage());
        worked = false;
      } catch (RuntimeException e) {
        log.error("Could not finish order {}", id, e);
        worked = false;
      }
    }
    return worked;
  }

  @Scheduled(initialDelay = 1, fixedDelay = 5, timeUnit = TimeUnit.MINUTES)
  void reportStuckOrders() {
    long count = orders.countByLastProblemNotNullAndCreatedAtBefore(Instant.now().minus(LONG));
    if (count > 0) {
      log.error("{} orders are stuck. See /api/v1/managed-orders/stuck.", count);
    }
  }
}
