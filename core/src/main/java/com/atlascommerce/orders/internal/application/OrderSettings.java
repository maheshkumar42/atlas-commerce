package com.atlascommerce.orders.internal.application;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * How we handle orders.
 *
 * @param finishWithin an order that is not confirmed after this time is cancelled
 */
@ConfigurationProperties("atlas.orders")
record OrderSettings(Duration finishWithin) {

  OrderSettings {
    if (finishWithin == null || !finishWithin.isPositive()) {
      throw new IllegalArgumentException("Orders need a time limit");
    }
  }
}
