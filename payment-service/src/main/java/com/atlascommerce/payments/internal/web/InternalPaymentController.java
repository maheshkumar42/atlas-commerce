package com.atlascommerce.payments.internal.web;

import com.atlascommerce.payments.PaymentStatus;
import com.atlascommerce.payments.Payments;
import com.atlascommerce.platform.Access;
import com.atlascommerce.platform.ConflictException;
import com.atlascommerce.platform.Money;
import io.swagger.v3.oas.annotations.Hidden;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.UUID;
import java.util.function.Supplier;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * For the core, not for people. Every request is safe to repeat. The folder "contracts" describes
 * them.
 */
@Hidden
@RestController
@PreAuthorize(Access.PROCESS_PAYMENTS)
@RequestMapping("/internal/v1/payments/{orderId}")
class InternalPaymentController {

  record Authorization(@NotNull Money amount, @NotBlank @Size(max = 100) String token) {}

  record Capture(@NotNull UUID attempt) {}

  record Cancellation(@NotNull Money amount) {}

  record Refund(@NotBlank @Size(max = 200) String reason) {}

  record Result(PaymentStatus status) {}

  /**
   * @param released false if the provider has not confirmed it yet
   */
  record CancellationResult(boolean released) {}

  private final Payments payments;

  InternalPaymentController(Payments payments) {
    this.payments = payments;
  }

  @PostMapping("/authorization")
  Result authorize(@PathVariable UUID orderId, @Valid @RequestBody Authorization request) {
    return new Result(payments.authorize(orderId, request.amount(), request.token()));
  }

  @PostMapping("/capture")
  Result capture(@PathVariable UUID orderId, @Valid @RequestBody Capture request) {
    return new Result(refuseNonsense(() -> payments.capture(orderId, request.attempt())));
  }

  @PostMapping("/cancellation")
  CancellationResult cancel(@PathVariable UUID orderId, @Valid @RequestBody Cancellation request) {
    return new CancellationResult(refuseNonsense(() -> payments.cancel(orderId, request.amount())));
  }

  @PostMapping("/refund")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  void refundRest(@PathVariable UUID orderId, @Valid @RequestBody Refund request) {
    payments.refundRest(orderId, request.reason());
  }

  /** For example, cancelling a payment after we have taken the money. */
  private static <T> T refuseNonsense(Supplier<T> action) {
    try {
      return action.get();
    } catch (IllegalStateException e) {
      throw new ConflictException(e.getMessage());
    }
  }
}
