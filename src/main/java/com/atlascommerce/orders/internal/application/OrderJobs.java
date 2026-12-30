package com.atlascommerce.orders.internal.application;

import com.atlascommerce.orders.internal.persistence.OrderRepository;
import java.time.Duration;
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
class OrderJobs {

  private static final Logger log = LoggerFactory.getLogger(OrderJobs.class);
  private static final int BATCH_SIZE = 500;

  /** Younger orders are probably still being handled by the request that placed them. */
  private static final Duration STUCK_AFTER = Duration.ofMinutes(1);

  private final OrderRepository orders;
  private final OrderProcess process;

  OrderJobs(OrderRepository orders, OrderProcess process) {
    this.orders = orders;
    this.process = process;
  }

  @Scheduled(initialDelay = 15, fixedDelay = 15, timeUnit = TimeUnit.SECONDS)
  void finishOrders() {
    Instant now = Instant.now();
    for (UUID id : orders.findUnfinished(now.minus(STUCK_AFTER), now, Limit.of(BATCH_SIZE))) {
      try {
        process.resume(id);
      } catch (RuntimeException e) {
        log.error("Could not finish order {}", id, e);
      }
    }
  }
}
