package com.atlascommerce.payments.internal.application;

import com.atlascommerce.platform.Money;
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

  /** Releases the money that is held. */
  Answer cancelAuthorization(UUID key, String authorizationId);
}
