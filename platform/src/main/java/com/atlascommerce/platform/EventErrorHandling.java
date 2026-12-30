package com.atlascommerce.platform;

import java.time.Duration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.RecoverableDataAccessException;
import org.springframework.dao.TransientDataAccessException;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.kafka.support.KafkaUtils;
import org.springframework.transaction.TransactionException;
import org.springframework.util.backoff.BackOff;
import org.springframework.util.backoff.ExponentialBackOff;

/**
 * Decides what happens when an event cannot be handled.
 *
 * <p>During an outage every event would fail, so we wait until it is over. Otherwise the event
 * itself is the problem. It gets a few more chances and then becomes a dead letter, so that it does
 * not block the events behind it.
 */
@Configuration(proxyBeanMethods = false)
class EventErrorHandling {

  private static final int RETRIES = 3;

  /** Much shorter than the 5 minutes after which Kafka thinks that a consumer is dead. */
  private static final Duration LONGEST_WAIT = Duration.ofSeconds(30);

  @Bean
  DefaultErrorHandler eventErrorHandler(DeadLetters deadLetters) {
    var handler =
        new DefaultErrorHandler((message, exception) ->
            deadLetters.save(KafkaUtils.getConsumerGroupId(), message, exception));
    handler.setBackOffFunction((message, exception) -> backOff(exception));
    return handler;
  }

  static BackOff backOff(Exception exception) {
    var backOff = new ExponentialBackOff(1000, 2);
    backOff.setMaxInterval(LONGEST_WAIT.toMillis());
    if (!isOutage(exception)) {
      backOff.setMaxAttempts(RETRIES);
    }
    return backOff;
  }

  /** Whether the database is the problem, and not the event. */
  static boolean isOutage(Throwable exception) {
    for (Throwable cause = exception; cause != null; cause = cause.getCause()) {
      if (cause instanceof TransactionException
          || cause instanceof TransientDataAccessException
          || cause instanceof RecoverableDataAccessException
          || cause instanceof DataAccessResourceFailureException) {
        return true;
      }
    }
    return false;
  }
}
