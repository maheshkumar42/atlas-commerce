package com.atlascommerce.payments.internal.application;

import com.atlascommerce.payments.internal.domain.PaymentState;
import com.atlascommerce.payments.internal.persistence.PaymentRepository;
import com.atlascommerce.payments.internal.persistence.RefundRepository;
import com.atlascommerce.platform.NotFoundException;
import com.atlascommerce.platform.PageView;
import java.util.UUID;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional(readOnly = true)
public class PaymentQueries {

  /** IDs increase over time, so this is also the order in which they were created. */
  private static final Sort NEWEST_FIRST = Sort.by("id").descending();

  private final PaymentRepository payments;
  private final RefundRepository refunds;

  PaymentQueries(PaymentRepository payments, RefundRepository refunds) {
    this.payments = payments;
    this.refunds = refunds;
  }

  public PaymentView get(UUID orderId) {
    return payments
        .findByOrderId(orderId)
        .map(payment -> PaymentView.of(payment, refunds.findByPaymentIdOrderById(payment.getId())))
        .orElseThrow(() -> notFound(orderId));
  }

  /**
   * Finds payments of all customers.
   *
   * @param state only payments in this state, or null for all
   */
  public PageView<PaymentSummary> findAll(PaymentState state, int page, int size) {
    var request = PageRequest.of(page, size, NEWEST_FIRST);
    var found = state == null ? payments.findAll(request) : payments.findByState(state, request);
    return PageView.of(found.map(PaymentSummary::of));
  }

  static NotFoundException notFound(UUID orderId) {
    return new NotFoundException("Order " + orderId + " has no payment.");
  }
}
