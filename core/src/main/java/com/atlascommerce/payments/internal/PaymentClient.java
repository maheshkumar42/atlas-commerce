package com.atlascommerce.payments.internal;

import com.atlascommerce.identity.ServiceTokens;
import com.atlascommerce.payments.PaymentStatus;
import com.atlascommerce.payments.Payments;
import com.atlascommerce.platform.Money;
import com.atlascommerce.platform.ServiceClients;
import java.net.URI;
import java.time.Duration;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.client.HttpServerErrorException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;

/**
 * Asks the payment service.
 *
 * <p>Without a clear answer, the result is unknown: the money may be held or not. The order then
 * asks again later, which is safe, because the service does everything only once.
 */
@Component
class PaymentClient implements Payments {

  private static final Logger log = LoggerFactory.getLogger(PaymentClient.class);

  private record Authorization(Money amount, String token) {}

  private record Capture(UUID attempt) {}

  private record Cancellation(Money amount) {}

  private record Refund(String reason) {}

  private record Result(PaymentStatus status) {}

  private record CancellationResult(boolean released) {}

  private final RestClient http;

  PaymentClient(
      @Value("${atlas.payment-service.url}") URI url,
      @Value("${atlas.payment-service.timeout}") Duration timeout,
      ServiceTokens tokens) {
    this.http =
        ServiceClients.builder(url, timeout)
            .requestInterceptor((request, body, execution) -> {
              request.getHeaders().setBearerAuth(tokens.create("payments:process"));
              return execution.execute(request, body);
            })
            .build();
  }

  @Override
  public PaymentStatus authorize(UUID orderId, Money amount, String token) {
    return ask(orderId, "authorization", new Authorization(amount, token), Result.class)
        .map(Result::status)
        .orElse(PaymentStatus.UNKNOWN);
  }

  @Override
  public PaymentStatus capture(UUID orderId, UUID attempt) {
    return ask(orderId, "capture", new Capture(attempt), Result.class)
        .map(Result::status)
        .orElse(PaymentStatus.UNKNOWN);
  }

  @Override
  public boolean cancel(UUID orderId, Money amount) {
    return ask(orderId, "cancellation", new Cancellation(amount), CancellationResult.class)
        .map(CancellationResult::released)
        .orElse(false);
  }

  /** Throws an exception if the service does not answer, so that the order tries again later. */
  @Override
  public void refundRest(UUID orderId, String reason) {
    requireNoTransaction();
    post(orderId, "refund", new Refund(reason)).toBodilessEntity();
  }

  /**
   * @return nothing if we do not know what happened. If the service refuses the request, this
   *     throws an exception, because repeating it would not help.
   */
  private <T> Optional<T> ask(UUID orderId, String action, Object request, Class<T> type) {
    requireNoTransaction();
    try {
      return Optional.of(post(orderId, action, request).requiredBody(type));
    } catch (ResourceAccessException | HttpServerErrorException e) {
      log.warn("The payment service did not answer: {}", e.getMessage());
      return Optional.empty();
    }
  }

  private RestClient.ResponseSpec post(UUID orderId, String action, Object request) {
    return http.post()
        .uri("/internal/v1/payments/{orderId}/{action}", orderId, action)
        .body(request)
        .retrieve();
  }

  private static void requireNoTransaction() {
    if (TransactionSynchronizationManager.isActualTransactionActive()) {
      throw new IllegalStateException("Call the payment service outside a database transaction");
    }
  }
}
