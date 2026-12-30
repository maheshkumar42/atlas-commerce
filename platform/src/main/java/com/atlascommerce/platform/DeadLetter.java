package com.atlascommerce.platform;

import java.time.Instant;
import java.util.UUID;

/** An event that a consumer could not handle, and why. */
record DeadLetter(
    UUID id,
    String consumer,
    String topic,
    int partition,
    long offset,
    String eventId,
    String type,
    String time,
    String correlationId,
    String payload,
    String error,
    Instant failedAt) {}
