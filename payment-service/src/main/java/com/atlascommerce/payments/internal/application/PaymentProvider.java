package com.atlascommerce.payments.internal.application;

import com.atlascommerce.platform.Money;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * The company that moves the money. Nothing outside the provider package knows which one it is.
 *
 * <p>Repeating a call with the same key never repeats its effect, and returns the first answer.
 */
public interface PaymentProvider {

  sealed interface Answer {}

  /**
   * The provider did it.
   *
   * @param reference the provider's ID for the money it holds
   */
  record Approved(String reference) implements Answer {}

  /** The provider refused. Nothing happened. */
  record Declined(String reason) implements Answer {}

  /** There was no clear answer, so we do not know whether it happened. */
  record Unknown() implements Answer {}

  /**
   * Holds money on a card.
   *
   * @param orderId lets people find the order in the provider's records
   */
  Answer authorize(UUID key, UUID orderId, Money amount, String token);

  /** Takes the money that is held. */
  Answer capture(UUID key, String authorizationId);

  /** Releases the money that is held. */
  Answer cancelAuthorization(UUID key, String authorizationId);

  /** Returns money that was taken. */
  Answer refund(UUID key, String authorizationId, Money amount);

  /**
   * What the provider knows about a payment.
   *
   * @param reference our order ID, as we sent it
   * @param refunded how much of the amount was returned
   */
  record ProviderRecord(
      String id,
      String reference,
      BigDecimal amount,
      State state,
      BigDecimal refunded,
      Instant updatedAt) {

    public enum State {
      HELD,
      CAPTURED,
      VOIDED
    }

    /** Comparing with an incomplete record would report differences that do not exist. */
    public ProviderRecord {
      Objects.requireNonNull(id, "id");
      Objects.requireNonNull(amount, "amount");
      Objects.requireNonNull(state, "state");
      Objects.requireNonNull(refunded, "refunded");
      Objects.requireNonNull(updatedAt, "updatedAt");
    }
  }

  /**
   * Returns every payment that changed since then.
   *
   * @throws com.atlascommerce.platform.UnavailableException when there is no complete answer
   */
  List<ProviderRecord> findChangedSince(Instant since);
}
