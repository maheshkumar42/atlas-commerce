package com.atlascommerce.payments.internal.application;

import com.atlascommerce.payments.internal.application.PaymentProvider.Approved;
import com.atlascommerce.payments.internal.application.PaymentProvider.Declined;
import com.atlascommerce.payments.internal.application.PaymentProvider.Unknown;
import com.atlascommerce.payments.internal.domain.Payment;
import com.atlascommerce.payments.internal.domain.Refund;
import com.atlascommerce.payments.internal.persistence.PaymentRepository;
import com.atlascommerce.payments.internal.persistence.RefundRepository;
import com.atlascommerce.platform.AuditLog;
import com.atlascommerce.platform.ConflictException;
import com.atlascommerce.platform.Money;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import java.util.function.BiConsumer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Returns captured money to customers.
 *
 * <p>A refund counts towards the limit from the moment it is requested. So two refunds at the same
 * time can never return more than we took.
 */
@Service
public class RefundService {

  private static final Logger log = LoggerFactory.getLogger(RefundService.class);

  private record Attempt(String authorizationId, Money amount) {}

  private final PaymentRepository payments;
  private final RefundRepository refunds;
  private final PaymentProvider provider;
  private final PaymentEvents events;
  private final AuditLog audit;
  private final TransactionTemplate transaction;

  RefundService(
      PaymentRepository payments,
      RefundRepository refunds,
      PaymentProvider provider,
      PaymentEvents events,
      AuditLog audit,
      TransactionTemplate transaction) {
    this.payments = payments;
    this.refunds = refunds;
    this.provider = provider;
    this.events = events;
    this.audit = audit;
    this.transaction = transaction;
  }

  /** Repeating a request with the same key returns the same refund. */
  public RefundView refund(UUID orderId, UUID idempotencyKey, Money amount, String reason) {
    Refund refund =
        transaction.execute(status -> {
          Payment payment = lock(orderId);
          return refunds
              .findByPaymentIdAndIdempotencyKey(payment.getId(), idempotencyKey)
              .map(existing -> requireSame(existing, amount, reason))
              .orElseGet(() -> {
                payment.requestRefund(amount);
                audit.record("payment.refunded", orderId, amount.amount() + " USD: " + reason);
                return refunds.save(new Refund(payment.getId(), idempotencyKey, amount, reason));
              });
        });
    if (refund.isPending()) {
      resume(refund.getId());
    }
    return RefundView.of(refunds.findById(refund.getId()).orElseThrow());
  }

  /** The order ID is the key of this refund, so it is requested only once. */
  void refundRest(UUID orderId, String reason) {
    UUID refundId =
        transaction.execute(status -> {
          Payment payment = lock(orderId);
          var existing = refunds.findByPaymentIdAndIdempotencyKey(payment.getId(), orderId);
          Money rest = payment.getRefundable();
          if (existing.isPresent() || rest.equals(Money.ZERO)) {
            return null;
          }
          payment.requestRefund(rest);
          audit.record("payment.refunded", orderId, rest.amount() + " USD: " + reason);
          return refunds.save(new Refund(payment.getId(), orderId, rest, reason)).getId();
        });
    if (refundId != null) {
      resume(refundId);
    }
  }

  /** Asks the provider, again if necessary. Without an answer, the refund stays pending. */
  void resume(UUID refundId) {
    startAttempt(refundId)
        .ifPresent(attempt -> {
          switch (provider.refund(refundId, attempt.authorizationId(), attempt.amount())) {
            case Approved ignored ->
                finish(
                    refundId,
                    (payment, refund) -> {
                      refund.succeed();
                      payment.refundSucceeded(Money.usd(refunds.sumSucceeded(payment.getId())));
                      events.publishRefunded(payment, refund);
                    });
            case Declined(String why) -> {
              log.error("The provider refused refund {}. The customer still waits.", refundId);
              finish(
                  refundId,
                  (payment, refund) -> {
                    refund.fail(why);
                    payment.refundFailed(refund.getAmount());
                  });
            }
            case Unknown() -> {
              // A job asks again later.
            }
          }
        });
  }

  /** Returns nothing if the refund is already finished. */
  private Optional<Attempt> startAttempt(UUID refundId) {
    return transaction.execute(status -> {
      Payment payment = payments.findAndLockByRefund(refundId).orElseThrow();
      return refunds
          .findById(refundId)
          .filter(Refund::isPending)
          .map(refund -> {
            refund.planNextAttempt(Instant.now());
            return new Attempt(payment.getAuthorizationId(), refund.getAmount());
          });
    });
  }

  /** Does nothing if another thread already saved the answer. */
  private void finish(UUID refundId, BiConsumer<Payment, Refund> change) {
    transaction.executeWithoutResult(status -> {
      Payment payment = payments.findAndLockByRefund(refundId).orElseThrow();
      refunds
          .findById(refundId)
          .filter(Refund::isPending)
          .ifPresent(refund -> change.accept(payment, refund));
    });
  }

  private Payment lock(UUID orderId) {
    return payments.findAndLock(orderId).orElseThrow(() -> PaymentQueries.notFound(orderId));
  }

  private static Refund requireSame(Refund existing, Money amount, String reason) {
    if (!existing.matches(amount, reason)) {
      throw new ConflictException("This idempotency key was used for a different refund.");
    }
    return existing;
  }
}
