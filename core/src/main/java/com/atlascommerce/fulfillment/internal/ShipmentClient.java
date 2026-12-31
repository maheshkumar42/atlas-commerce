package com.atlascommerce.fulfillment.internal;

import com.atlascommerce.fulfillment.DeliveryAddress;
import com.atlascommerce.fulfillment.ShipmentItem;
import com.atlascommerce.fulfillment.ShipmentRequest;
import com.atlascommerce.fulfillment.ShipmentTracking;
import com.atlascommerce.fulfillment.Shipments;
import com.atlascommerce.identity.ServiceTokens;
import com.atlascommerce.platform.ServiceClients;
import com.atlascommerce.platform.UnavailableException;
import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpMethod;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.HttpServerErrorException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;

/**
 * Asks the fulfillment service.
 *
 * <p>Without a clear answer, every method throws an {@link UnavailableException}. The order then
 * stays as it is and tries again later, which is safe, because the service does everything only
 * once.
 */
@Component
class ShipmentClient implements Shipments {

  private static final String PATH = "/internal/v1/orders/{orderId}/shipment";

  private record Request(UUID warehouseId, List<ShipmentItem> items, DeliveryAddress address) {}

  private final RestClient http;
  private final ServiceTokens tokens;

  ShipmentClient(
      @Value("${atlas.fulfillment-service.url}") URI url,
      @Value("${atlas.fulfillment-service.timeout}") Duration timeout,
      ServiceTokens tokens) {
    this.http = ServiceClients.builder(url, timeout).build();
    this.tokens = tokens;
  }

  @Override
  public void request(ShipmentRequest request) {
    var body = new Request(request.warehouseId(), request.items(), request.address());
    ask(() ->
        prepare(HttpMethod.PUT, "", request.orderId(), "shipments:process")
            .body(body)
            .retrieve()
            .toBodilessEntity());
  }

  @Override
  public void release(UUID orderId) {
    post(orderId, "/release");
  }

  @Override
  public void cancel(UUID orderId) {
    post(orderId, "/cancellation");
  }

  @Override
  public Optional<ShipmentTracking> find(UUID orderId) {
    try {
      return Optional.of(
          ask(() ->
              prepare(HttpMethod.GET, "", orderId, "shipments:track")
                  .retrieve()
                  .requiredBody(ShipmentTracking.class)));
    } catch (HttpClientErrorException.NotFound e) {
      return Optional.empty();
    }
  }

  private void post(UUID orderId, String action) {
    ask(() ->
        prepare(HttpMethod.POST, action, orderId, "shipments:process")
            .retrieve()
            .toBodilessEntity());
  }

  private RestClient.RequestBodySpec prepare(
      HttpMethod method, String action, UUID orderId, String permission) {
    return http.method(method)
        .uri(PATH + action, orderId)
        .headers(headers -> headers.setBearerAuth(tokens.create(permission)));
  }

  private static <T> T ask(Supplier<T> request) {
    if (TransactionSynchronizationManager.isActualTransactionActive()) {
      throw new IllegalStateException(
          "Call the fulfillment service outside a database transaction");
    }
    try {
      return request.get();
    } catch (ResourceAccessException | HttpServerErrorException e) {
      throw new UnavailableException("The warehouse does not answer. Try again soon.", e);
    }
  }
}
