package com.atlascommerce.platform;

import java.util.List;

/**
 * Reacts to events of other modules.
 *
 * <p>It also needs a method with {@code @KafkaListener} that passes each message to {@link
 * EventInbox#receive}.
 */
public interface EventConsumer {

  /** Also the name of the Kafka consumer group. Never change it, or every event arrives again. */
  String name();

  List<String> topics();

  /**
   * Handles one event, in a transaction that also remembers its ID. So its changes are saved
   * exactly once, even if the event arrives twice. Ignore unknown types.
   */
  void handle(ReceivedEvent event);
}
