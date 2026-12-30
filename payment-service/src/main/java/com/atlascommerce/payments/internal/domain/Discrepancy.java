package com.atlascommerce.payments.internal.domain;

import jakarta.persistence.Embeddable;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;

/**
 * Something that a person has to look at, because our records and the provider's do not agree.
 *
 * @param orderId the order as the provider knows it, so it may not be an order of ours
 * @param authorizationId the provider's ID, or null if we never got one
 */
@Embeddable
public record Discrepancy(
    @Enumerated(EnumType.STRING) Type type,
    String orderId,
    String authorizationId,
    String details) {

  public enum Type {
    /** We think that the provider has this payment, but it does not. */
    MISSING_AT_PROVIDER,
    /** The provider has a payment that we know nothing about. */
    UNKNOWN_TO_US,
    /** Both have it, but with different amounts or states. */
    DIFFERENT,
    /** We have been asking for more than an hour, and still do not know the result. */
    UNRESOLVED
  }
}
