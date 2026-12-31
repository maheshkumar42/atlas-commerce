package com.atlascommerce.orders.internal.application;

import com.atlascommerce.orders.internal.persistence.OrderRepository;
import com.atlascommerce.platform.Measured;
import com.atlascommerce.platform.Measurement;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.springframework.stereotype.Component;

@Component
class OrderMeasurements implements Measured {

  /** Most problems are over sooner, because a job tries again. */
  private static final Duration NORMAL = Duration.ofMinutes(5);

  private final OrderRepository orders;

  OrderMeasurements(OrderRepository orders) {
    this.orders = orders;
  }

  @Override
  public List<Measurement> measurements() {
    return List.of(
        new Measurement(
            "atlas.orders.stuck",
            "Orders older than 5 minutes that have a problem",
            () -> orders.countByLastProblemNotNullAndCreatedAtBefore(Instant.now().minus(NORMAL))));
  }
}
