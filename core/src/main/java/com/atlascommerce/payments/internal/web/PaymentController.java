package com.atlascommerce.payments.internal.web;

import com.atlascommerce.payments.internal.application.PaymentQueries;
import com.atlascommerce.payments.internal.application.PaymentSummary;
import com.atlascommerce.payments.internal.application.PaymentView;
import com.atlascommerce.payments.internal.application.RefundService;
import com.atlascommerce.payments.internal.application.RefundView;
import com.atlascommerce.payments.internal.domain.PaymentState;
import com.atlascommerce.platform.Access;
import com.atlascommerce.platform.Money;
import com.atlascommerce.platform.PageRequest;
import com.atlascommerce.platform.PageView;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.util.UUID;
import org.springdoc.core.annotations.ParameterObject;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** Payments and refunds, for payment admins. A payment is found by the ID of its order. */
@RestController
@PreAuthorize(Access.MANAGE_PAYMENTS)
@RequestMapping("/api/v1/payments")
class PaymentController {

  record RefundRequest(
      @NotNull @Positive @Digits(integer = 17, fraction = 2) BigDecimal amount,
      @NotBlank @Size(max = 200) String reason) {}

  private final PaymentQueries payments;
  private final RefundService refunds;

  PaymentController(PaymentQueries payments, RefundService refunds) {
    this.payments = payments;
    this.refunds = refunds;
  }

  @GetMapping
  PageView<PaymentSummary> findAll(
      @RequestParam(required = false) PaymentState state,
      @Valid @ParameterObject @ModelAttribute PageRequest page) {
    return payments.findAll(state, page.page(), page.size());
  }

  @GetMapping("/{orderId}")
  PaymentView get(@PathVariable UUID orderId) {
    return payments.get(orderId);
  }

  /**
   * Returns money to the customer. The Idempotency-Key header is a new UUID for each refund, reused
   * only to repeat the same request.
   *
   * <p>A PENDING refund has no answer from the provider yet. It is finished automatically.
   */
  @PostMapping("/{orderId}/refunds")
  @ResponseStatus(HttpStatus.CREATED)
  RefundView refund(
      @PathVariable UUID orderId,
      @RequestHeader("Idempotency-Key") UUID idempotencyKey,
      @Valid @RequestBody RefundRequest request) {
    return refunds.refund(orderId, idempotencyKey, Money.usd(request.amount()), request.reason());
  }
}
