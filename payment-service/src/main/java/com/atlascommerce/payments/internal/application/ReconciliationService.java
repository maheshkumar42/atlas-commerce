package com.atlascommerce.payments.internal.application;

import com.atlascommerce.payments.internal.application.PaymentProvider.ProviderRecord;
import com.atlascommerce.payments.internal.domain.Discrepancy;
import com.atlascommerce.payments.internal.domain.Payment;
import com.atlascommerce.payments.internal.domain.Reconciliation;
import com.atlascommerce.payments.internal.domain.Refund;
import com.atlascommerce.payments.internal.persistence.PaymentRepository;
import com.atlascommerce.payments.internal.persistence.ReconciliationRepository;
import com.atlascommerce.payments.internal.persistence.RefundRepository;
import com.atlascommerce.platform.Money;
import com.atlascommerce.platform.NotFoundException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Compares our payments with the provider's records, in both directions.
 *
 * <p>It reports differences but never repairs them, because a person must first understand the
 * cause.
 */
@Service
public class ReconciliationService {

  /** Two days, so that a missed day is covered by the next one. */
  private static final Duration PERIOD = Duration.ofDays(2);

  /** Newer changes may still be on their way between the two systems. */
  private static final Duration SETTLING_TIME = Duration.ofMinutes(5);

  /** The provider saves a change a little earlier than we do. */
  private static final Duration MARGIN = Duration.ofHours(1);

  private static final Duration UNRESOLVED_AFTER = Duration.ofHours(1);

  private static final Logger log = LoggerFactory.getLogger(ReconciliationService.class);

  private final PaymentRepository payments;
  private final RefundRepository refunds;
  private final ReconciliationRepository reconciliations;
  private final PaymentProvider provider;
  private final TransactionTemplate transaction;

  ReconciliationService(
      PaymentRepository payments,
      RefundRepository refunds,
      ReconciliationRepository reconciliations,
      PaymentProvider provider,
      TransactionTemplate transaction) {
    this.payments = payments;
    this.refunds = refunds;
    this.reconciliations = reconciliations;
    this.provider = provider;
    this.transaction = transaction;
  }

  public ReconciliationView run() {
    return run(Instant.now());
  }

  ReconciliationView run(Instant now) {
    Instant from = now.minus(PERIOD);
    // Before the transaction, because it calls the provider.
    List<ProviderRecord> records = provider.findChangedSince(from.minus(MARGIN));
    ReconciliationView result =
        transaction.execute(
            status -> ReconciliationView.of(reconciliations.save(compare(records, from, now))));
    if (!result.discrepancies().isEmpty()) {
      log.error(
          "Payment reconciliation {} found {} discrepancies",
          result.id(),
          result.discrepancies().size());
    }
    return result;
  }

  public List<ReconciliationSummary> findLatest() {
    return reconciliations.findTop30ByOrderByIdDesc().stream()
        .map(ReconciliationSummary::of)
        .toList();
  }

  public ReconciliationView get(UUID id) {
    return transaction.execute(status ->
        reconciliations
            .findById(id)
            .map(ReconciliationView::of)
            .orElseThrow(() -> new NotFoundException("Reconciliation " + id + " does not exist.")));
  }

  private Reconciliation compare(List<ProviderRecord> records, Instant from, Instant now) {
    Instant until = now.minus(SETTLING_TIME);
    var theirs =
        records.stream().collect(Collectors.toMap(ProviderRecord::id, Function.identity()));
    Map<String, Payment> ours =
        payments.findByAuthorizationIdIn(theirs.keySet()).stream()
            .collect(Collectors.toMap(Payment::getAuthorizationId, Function.identity()));
    var found = new ArrayList<Discrepancy>();
    int compared = 0;

    for (ProviderRecord record : records) {
      Payment payment = ours.get(record.id());
      if (!record.updatedAt().isBefore(until)) {
        continue;
      }
      if (payment == null) {
        if (!isStillAuthorizing(record.reference())) {
          found.add(
              discrepancy(
                  Discrepancy.Type.UNKNOWN_TO_US,
                  record,
                  "The provider has %s %s".formatted(record.state(), record.amount())));
        }
      } else if (payment.getUpdatedAt().isBefore(until) && isSettled(payment)) {
        compared++;
        if (!agree(payment, record)) {
          found.add(discrepancy(Discrepancy.Type.DIFFERENT, record, describe(payment, record)));
        }
      }
    }
    for (Payment payment : payments.findChangedBetween(from, until)) {
      if (!theirs.containsKey(payment.getAuthorizationId()) && isSettled(payment)) {
        found.add(
            discrepancy(
                Discrepancy.Type.MISSING_AT_PROVIDER,
                payment,
                "We have %s %s".formatted(payment.getState(), payment.getAmount().amount())));
      }
    }
    for (Payment payment : payments.findUnresolved(now.minus(UNRESOLVED_AFTER))) {
      found.add(
          discrepancy(Discrepancy.Type.UNRESOLVED, payment, "The state is " + payment.getState()));
    }
    return new Reconciliation(from, compared, found);
  }

  /** While we wait for an answer, a difference is normal. */
  private boolean isSettled(Payment payment) {
    return payment.getPendingOperation().isEmpty()
        && !refunds.existsByPaymentIdAndState(payment.getId(), Refund.State.PENDING);
  }

  /** The money may be held already, while we still wait for the answer that has its ID. */
  private boolean isStillAuthorizing(String reference) {
    try {
      return payments
          .findByOrderId(UUID.fromString(reference))
          .flatMap(Payment::getPendingOperation)
          .isPresent();
    } catch (IllegalArgumentException e) {
      return false;
    }
  }

  private static boolean agree(Payment payment, ProviderRecord record) {
    return payment.getAmount().equals(Money.usd(record.amount()))
        && payment.getRefundTotal().equals(Money.usd(record.refunded()))
        && expectedState(payment) == record.state();
  }

  private static ProviderRecord.State expectedState(Payment payment) {
    return switch (payment.getState()) {
      case AUTHORIZED, CAPTURE_FAILED -> ProviderRecord.State.HELD;
      case CAPTURED, PARTIALLY_REFUNDED, REFUNDED -> ProviderRecord.State.CAPTURED;
      case VOIDED -> ProviderRecord.State.VOIDED;
      case AUTHORIZATION_PENDING, CAPTURE_PENDING, VOID_PENDING, DECLINED ->
          throw new IllegalStateException("Payment " + payment.getId() + " is not settled");
    };
  }

  private static String describe(Payment payment, ProviderRecord record) {
    return "We have %s %s with %s refunded. The provider has %s %s with %s refunded."
        .formatted(
            payment.getState(),
            payment.getAmount().amount(),
            payment.getRefundTotal().amount(),
            record.state(),
            record.amount(),
            record.refunded());
  }

  private static Discrepancy discrepancy(
      Discrepancy.Type type, ProviderRecord record, String details) {
    return new Discrepancy(type, record.reference(), record.id(), details);
  }

  private static Discrepancy discrepancy(Discrepancy.Type type, Payment payment, String details) {
    return new Discrepancy(
        type, payment.getOrderId().toString(), payment.getAuthorizationId(), details);
  }
}
