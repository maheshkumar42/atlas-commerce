package com.atlascommerce.orders.internal.domain;

import jakarta.persistence.Embeddable;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import java.time.Instant;

/**
 * One step in the history of an order.
 *
 * @param reason shown to the customer, or null
 */
@Embeddable
public record StateChange(
    @Enumerated(EnumType.STRING) OrderState state, String reason, Instant changedAt) {}
