package com.atlascommerce.payments;

import com.atlascommerce.platform.DomainEvent;
import com.atlascommerce.platform.Money;
import java.util.UUID;

/** What happens to the payment of an order. The order ID is the key. */
public sealed interface PaymentEvent extends DomainEvent {

  String TOPIC = "atlas.payments";

  UUID orderId();

  @Override
  default String topic() {
    return TOPIC;
  }

  @Override
  default UUID key() {
    return orderId();
  }

  /** The money is held on the customer's card. */
  record Authorized(UUID orderId, Money amount) implements PaymentEvent {

    @Override
    public String type() {
      return "payment.authorized.v1";
    }
  }

  /** The customer's bank said no. */
  record Declined(UUID orderId, Money amount) implements PaymentEvent {

    @Override
    public String type() {
      return "payment.declined.v1";
    }
  }

  /** We have the money. */
  record Captured(UUID orderId, Money amount) implements PaymentEvent {

    @Override
    public String type() {
      return "payment.captured.v1";
    }
  }

  /** The provider refused to take the money that is held. It can be tried again. */
  record CaptureFailed(UUID orderId, Money amount) implements PaymentEvent {

    @Override
    public String type() {
      return "payment.capture-failed.v1";
    }
  }

  /** The money that was held is released. */
  record Voided(UUID orderId, Money amount) implements PaymentEvent {

    @Override
    public String type() {
      return "payment.voided.v1";
    }
  }

  /**
   * Money went back to the customer. This can happen several times for one payment.
   *
   * @param amount the amount of this refund only
   */
  record Refunded(UUID orderId, UUID refundId, Money amount) implements PaymentEvent {

    @Override
    public String type() {
      return "payment.refunded.v1";
    }
  }
}
