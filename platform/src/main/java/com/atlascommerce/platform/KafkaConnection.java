package com.atlascommerce.platform;

import java.time.Duration;
import org.apache.kafka.clients.admin.Admin;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.kafka.core.KafkaAdmin;
import org.springframework.stereotype.Component;

/** One connection for all questions about Kafka, because opening one is slow. */
@Component
class KafkaConnection implements DisposableBean {

  private final KafkaAdmin settings;

  private Admin admin;

  KafkaConnection(KafkaAdmin settings) {
    this.settings = settings;
  }

  /** Not opened at startup, because the application must also start while Kafka is down. */
  synchronized Admin get() {
    if (admin == null) {
      admin = Admin.create(settings.getConfigurationProperties());
    }
    return admin;
  }

  @Override
  public synchronized void destroy() {
    if (admin != null) {
      admin.close(Duration.ofSeconds(1));
    }
  }
}
