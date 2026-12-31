package com.atlascommerce.notifications.internal.application;

import com.atlascommerce.platform.ServiceClients;
import com.atlascommerce.platform.ServiceTokens;
import java.net.URI;
import java.time.Duration;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

/**
 * Asks the identity service for the email address of a customer.
 *
 * <p>It throws an exception if the service does not answer or does not know the customer. Then the
 * email waits for its next attempt.
 */
@Component
class Customers {

  private record CustomerEmail(String email) {}

  private final RestClient http;

  Customers(
      @Value("${atlas.identity-service.url}") URI url,
      @Value("${atlas.identity-service.timeout}") Duration timeout,
      ServiceClients clients,
      ServiceTokens tokens) {
    this.http =
        clients
            .builder("identity-service", url, timeout)
            .requestInterceptor(tokens.signIn("customers:read"))
            .build();
  }

  String getEmail(UUID customerId) {
    return http.get()
        .uri("/internal/v1/customers/{id}/email", customerId)
        .retrieve()
        .requiredBody(CustomerEmail.class)
        .email();
  }
}
