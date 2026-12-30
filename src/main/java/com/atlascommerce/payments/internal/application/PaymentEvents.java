package com.atlascommerce.payments.internal.application;

import com.atlascommerce.payments.PaymentEvent;
import com.atlascommerce.payments.internal.domain.Payment;
import com.atlascommerce.payments.internal.domain.PaymentState;
import com.atlascommerce.payments.internal.domain.Refund;
import com.atlascommerce.platform.EventOutbox;
import org.apache.kafka.clients.admin.NewTopic;
import org.springframework.context.annotation.Bean;
import org.springframework.kafka.config.TopicBuilder;
import org.springframework.stereotype.Component;

/** Tells the rest of the world what happened to a payment. */
@Component
class PaymentEvents {

  private final EventOutbox outbox;

  PaymentEvents(EventOutbox outbox) {
    this.outbox = outbox;
  }

  @Bean
  static NewTopic paymentTopic() {
    return TopicBuilder.name(PaymentEvent.TOPIC).partitions(3).build();
  }

  /** Publishes nothing while we wait for the provider, because nothing has happened yet. */
  void publishChange(PaymentState before, Payment payment) {
    if (payment.getState() == before) {
      return;
    }
    var orderId = payment.getOrderId();
    var amount = payment.getAmount();
    switch (payment.getState()) {
      case AUTHORIZED -> outbox.publish(new PaymentEvent.Authorized(orderId, amount));
      case DECLINED -> outbox.publish(new PaymentEvent.Declined(orderId, amount));
      case CAPTURED -> outbox.publish(new PaymentEvent.Captured(orderId, amount));
      case CAPTURE_FAILED -> outbox.publish(new PaymentEvent.CaptureFailed(orderId, amount));
      case VOIDED -> outbox.publish(new PaymentEvent.Voided(orderId, amount));
      default -> {}
    }
  }

  void publishRefunded(Payment payment, Refund refund) {
    outbox.publish(
        new PaymentEvent.Refunded(payment.getOrderId(), refund.getId(), refund.getAmount()));
  }
}
