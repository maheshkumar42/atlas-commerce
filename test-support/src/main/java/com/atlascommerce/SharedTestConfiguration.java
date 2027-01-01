package com.atlascommerce;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** Starts what every service needs in its tests. */
@TestConfiguration(proxyBeanMethods = false)
public class SharedTestConfiguration {

  @Bean
  @ServiceConnection
  PostgreSQLContainer postgresContainer() {
    return new PostgreSQLContainer("postgres:18");
  }

  @Bean
  @ServiceConnection
  KafkaContainer kafkaContainer() {
    return new KafkaContainer("apache/kafka-native:4.4.0")
        .withEnv("KAFKA_AUTO_CREATE_TOPICS_ENABLE", "false")
        // Testcontainers copies the start script into the container. Very rarely, Kafka runs it too
        // early and stops with "Text file busy". The next container then works.
        .withStartupAttempts(3);
  }

  @Bean
  FakeMailSender mailSender() {
    return new FakeMailSender();
  }
}
