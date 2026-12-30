package com.atlascommerce.notifications.internal.application;

import com.atlascommerce.notifications.internal.domain.Parcel;
import java.util.UUID;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

/**
 * Asks the core for what an email needs.
 *
 * <p>Every method throws an exception if the core does not answer or does not know it. Then the
 * email waits for its next attempt.
 */
@Component
class Core {

  private record CustomerEmail(String email) {}

  private final RestClient http;

  Core(RestClient coreClient) {
    this.http = coreClient;
  }

  String getEmail(UUID customerId) {
    return http.get()
        .uri("/internal/v1/customers/{id}/email", customerId)
        .retrieve()
        .requiredBody(CustomerEmail.class)
        .email();
  }

  Parcel getParcel(UUID orderId) {
    return http.get()
        .uri("/internal/v1/orders/{id}/shipment", orderId)
        .retrieve()
        .requiredBody(Parcel.class);
  }
}
