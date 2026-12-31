package com.atlascommerce.orders;

import com.atlascommerce.Crashes;
import com.atlascommerce.fulfillment.Shipments;
import com.atlascommerce.inventory.StockReservations;
import com.atlascommerce.payments.Payments;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;

/** Crashes around every commit, and around every call to another service. */
@TestConfiguration(proxyBeanMethods = false)
class CrashConfiguration {

  @Bean
  static BeanPostProcessor crashes() {
    return Crashes.around(StockReservations.class, Payments.class, Shipments.class);
  }
}
