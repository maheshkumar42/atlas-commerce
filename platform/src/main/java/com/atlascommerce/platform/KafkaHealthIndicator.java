package com.atlascommerce.platform;

import java.util.concurrent.TimeUnit;
import org.springframework.boot.health.contributor.AbstractHealthIndicator;
import org.springframework.boot.health.contributor.Health;
import org.springframework.stereotype.Component;

/** Appears as "kafka" in /actuator/health. Spring Boot has this for all others that we use. */
@Component
class KafkaHealthIndicator extends AbstractHealthIndicator {

  private final KafkaConnection kafka;

  KafkaHealthIndicator(KafkaConnection kafka) {
    super("Kafka does not answer");
    this.kafka = kafka;
  }

  @Override
  protected void doHealthCheck(Health.Builder health) throws Exception {
    kafka.get().describeCluster().nodes().get(3, TimeUnit.SECONDS);
    health.up();
  }
}
