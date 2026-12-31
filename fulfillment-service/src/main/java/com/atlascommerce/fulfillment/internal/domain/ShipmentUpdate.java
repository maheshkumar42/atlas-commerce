package com.atlascommerce.fulfillment.internal.domain;

import jakarta.persistence.Embeddable;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import java.time.Instant;

/**
 * One step on the way to the customer.
 *
 * @param note shown to the customer, or null
 */
@Embeddable
public record ShipmentUpdate(
    @Enumerated(EnumType.STRING) ShipmentState state, String note, Instant happenedAt) {}
