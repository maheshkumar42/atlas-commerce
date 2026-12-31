package com.atlascommerce.notifications.internal.application;

import com.atlascommerce.notifications.internal.domain.Parcel;
import com.atlascommerce.platform.ServiceClients;
import com.atlascommerce.platform.ServiceTokens;
import java.net.URI;
import java.time.Duration;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

/**
 * Asks the fulfillment service about a parcel. Throws an exception if it does not answer. Then the
 * email waits for its next attempt.
 */
@Component
class Fulfillment {

  private final RestClient http;

  Fulfillment(
      @Value("${atlas.fulfillment-service.url}") URI url,
      @Value("${atlas.fulfillment-service.timeout}") Duration timeout,
      ServiceClients clients,
      ServiceTokens tokens) {
    this.http =
        clients
            .builder("fulfillment-service", url, timeout)
            .requestInterceptor(tokens.signIn("shipments:track"))
            .build();
  }

  Parcel getParcel(UUID orderId) {
    return http.get()
        .uri("/internal/v1/orders/{id}/shipment", orderId)
        .retrieve()
        .requiredBody(Parcel.class);
  }
}
