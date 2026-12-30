package com.atlascommerce.payments.internal.application;

import com.atlascommerce.payments.PaymentStatus;
import com.atlascommerce.payments.Payments;
import com.atlascommerce.payments.internal.application.PaymentProvider.Approved;
import com.atlascommerce.payments.internal.application.PaymentProvider.Declined;
import com.atlascommerce.payments.internal.application.PaymentProvider.Unknown;
import com.atlascommerce.payments.internal.domain.Operation;
import com.atlascommerce.payments.internal.domain.Payment;
import com.atlascommerce.payments.internal.domain.PaymentState;
import com.atlascommerce.payments.internal.persistence.PaymentRepository;
import com.atlascommerce.platform.Constraints;
import com.atlascommerce.platform.Money;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Supplier;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Saves what we want to do, asks the provider, and then saves the answer.
 *
 * <p>If the answer never arrives, the operation stays pending. The next call sends it again with
 * the same key, so its effect happens only once.
 */
@Service
class PaymentService implements Payments {

  private final PaymentRepository payments;
  private final PaymentProvider provider;
  private final RefundService refunds;
  private final PaymentEvents events;
  private final TransactionTemplate transaction;

  PaymentService(
      PaymentRepository payments,
      PaymentProvider provider,
      RefundService refunds,
      PaymentEvents events,
      TransactionTemplate transaction) {
    this.payments = payments;
    this.provider = provider;
    this.refunds = refunds;
    this.events = events;
    this.transaction = transaction;
  }

  @Override
  public PaymentStatus authorize(UUID orderId, Money amount, String token) {
    requireNoTransaction();
    Payment payment = findOrCreate(orderId, () -> Payment.authorizing(orderId, amount, token));
    if (payment.getState() == PaymentState.AUTHORIZATION_PENDING) {
      payment = finishPending(payment);
    }
    return switch (payment.getState()) {
      case AUTHORIZATION_PENDING -> PaymentStatus.UNKNOWN;
      case DECLINED -> PaymentStatus.DECLINED;
      case VOID_PENDING, VOIDED -> PaymentStatus.CANCELLED;
      default -> PaymentStatus.AUTHORIZED;
    };
  }

  @Override
  public PaymentStatus capture(UUID orderId, UUID attempt) {
    requireNoTransaction();
    Payment payment = change(orderId, saved -> saved.startCapturing(attempt));
    if (payment.getState() == PaymentState.CAPTURE_PENDING) {
      payment = finishPending(payment);
    }
    return switch (payment.getState()) {
      case CAPTURE_PENDING -> PaymentStatus.UNKNOWN;
      case CAPTURED, PARTIALLY_REFUNDED, REFUNDED -> PaymentStatus.CAPTURED;
      case CAPTURE_FAILED -> PaymentStatus.DECLINED;
      case VOID_PENDING, VOIDED -> PaymentStatus.CANCELLED;
      default ->
          throw new IllegalStateException(
              "The payment of order " + orderId + " is " + payment.getState());
    };
  }

  @Override
  public boolean cancel(UUID orderId, Money amount) {
    requireNoTransaction();
    Payment payment =
        findOrCreate(orderId, () -> Payment.cancelledBeforeItStarted(orderId, amount));
    if (payment.getState() == PaymentState.AUTHORIZATION_PENDING) {
      // We can only release the money when we know whether it is held.
      payment = finishPending(payment);
    }
    payment = change(orderId, Payment::startVoiding);
    if (payment.getState() == PaymentState.VOID_PENDING) {
      payment = finishPending(payment);
    }
    return switch (payment.getState()) {
      case VOIDED, DECLINED -> true;
      case AUTHORIZATION_PENDING, VOID_PENDING -> false;
      default ->
          throw new IllegalStateException(
              "The payment of order " + orderId + " is already " + payment.getState());
    };
  }

  @Override
  public void refundRest(UUID orderId, String reason) {
    requireNoTransaction();
    refunds.refundRest(orderId, reason);
  }

  /** Sends the pending operation to the provider, again if necessary, and saves the answer. */
  private Payment finishPending(Payment payment) {
    Operation operation = payment.getPendingOperation().orElseThrow();
    var answer =
        switch (operation.type()) {
          case AUTHORIZE ->
              provider.authorize(
                  operation.key(), payment.getOrderId(), payment.getAmount(), payment.getToken());
          case CAPTURE -> provider.capture(operation.key(), payment.getAuthorizationId());
          case VOID -> provider.cancelAuthorization(operation.key(), payment.getAuthorizationId());
        };
    return switch (answer) {
      case Approved(String reference) ->
          change(payment.getOrderId(), saved -> saved.succeeded(operation.key(), reference));
      case Declined(String reason) ->
          change(payment.getOrderId(), saved -> saved.declined(operation.key(), reason));
      case Unknown() -> payment;
    };
  }

  private Payment findOrCreate(UUID orderId, Supplier<Payment> newPayment) {
    try {
      return transaction.execute(status ->
          payments
              .findAndLock(orderId)
              .map(PaymentService::withOperations)
              .orElseGet(() -> payments.saveAndFlush(newPayment.get())));
    } catch (DataIntegrityViolationException e) {
      if (!Constraints.isViolated("uk_payment_order", e)) {
        throw e;
      }
      // Another thread created it at the same moment.
      return change(orderId, payment -> {});
    }
  }

  private Payment change(UUID orderId, Consumer<Payment> change) {
    return transaction.execute(status -> {
      Payment payment =
          payments.findAndLock(orderId).orElseThrow(() -> PaymentQueries.notFound(orderId));
      PaymentState before = payment.getState();
      change.accept(payment);
      events.publishChange(before, payment);
      return withOperations(payment);
    });
  }

  /** Loads the operations now, because it is not possible after the transaction. */
  private static Payment withOperations(Payment payment) {
    payment.getOperations();
    return payment;
  }

  private static void requireNoTransaction() {
    if (TransactionSynchronizationManager.isActualTransactionActive()) {
      throw new IllegalStateException("Call the payment provider outside a database transaction");
    }
  }
}
