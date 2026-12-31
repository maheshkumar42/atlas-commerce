package com.atlascommerce.inventory.internal;

import com.atlascommerce.identity.ServiceTokens;
import com.atlascommerce.inventory.StockLevel;
import com.atlascommerce.inventory.StockLevels;
import com.atlascommerce.inventory.StockReservation;
import com.atlascommerce.inventory.StockReservations;
import com.atlascommerce.platform.ServiceClients;
import com.atlascommerce.platform.UnavailableException;
import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpMethod;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.client.HttpServerErrorException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;

/**
 * Asks the inventory service.
 *
 * <p>Without a clear answer, every method throws an {@link UnavailableException}. It never means
 * that something is sold out. The order keeps its state and tries again later, which is safe,
 * because the service does everything only once.
 */
@Component
class InventoryClient implements StockReservations, StockLevels {

  private static final String RESERVE = "stock:reserve";
  private static final String COPY = "stock:copy";

  private record Item(String sku, int quantity) {}

  private record Request(List<Item> items) {}

  private record Result(boolean held, StockReservation reservation) {}

  private record Confirmation(boolean confirmed) {}

  private record Levels(List<StockLevel> levels) {}

  private final RestClient http;
  private final ServiceTokens tokens;

  InventoryClient(
      @Value("${atlas.inventory-service.url}") URI url,
      @Value("${atlas.inventory-service.timeout}") Duration timeout,
      ServiceTokens tokens) {
    this.http = ServiceClients.builder(url, timeout).build();
    this.tokens = tokens;
  }

  @Override
  public Optional<StockReservation> reserve(UUID orderId, Map<String, Integer> quantities) {
    var items =
        quantities.entrySet().stream()
            .map(item -> new Item(item.getKey(), item.getValue()))
            .toList();
    var result =
        ask(() ->
            prepare(HttpMethod.PUT, RESERVE, "/internal/v1/orders/{id}/reservation", orderId)
                .body(new Request(items))
                .retrieve()
                .requiredBody(Result.class));
    if (result.held() != (result.reservation() != null)) {
      throw new IllegalStateException("The answer for order " + orderId + " contradicts itself");
    }
    return Optional.ofNullable(result.reservation());
  }

  @Override
  public StockReservation get(UUID reservationId) {
    return ask(() ->
        prepare(HttpMethod.GET, RESERVE, "/internal/v1/reservations/{id}", reservationId)
            .retrieve()
            .requiredBody(StockReservation.class));
  }

  @Override
  public boolean confirm(UUID reservationId) {
    return ask(
            () -> change(reservationId, "confirmation").retrieve().requiredBody(Confirmation.class))
        .confirmed();
  }

  @Override
  public void release(UUID reservationId) {
    ask(() -> change(reservationId, "release").retrieve().toBodilessEntity());
  }

  @Override
  public void consume(UUID reservationId) {
    ask(() -> change(reservationId, "consumption").retrieve().toBodilessEntity());
  }

  @Override
  public List<StockLevel> findNext(String afterSku, UUID afterWarehouseId, int limit) {
    String path = "/internal/v1/stock-levels?limit={limit}";
    var request =
        afterSku == null
            ? prepare(HttpMethod.GET, COPY, path, limit)
            : prepare(
                HttpMethod.GET,
                COPY,
                path + "&afterSku={sku}&afterWarehouseId={warehouse}",
                limit,
                afterSku,
                afterWarehouseId);
    return ask(() -> request.retrieve().requiredBody(Levels.class)).levels();
  }

  private RestClient.RequestBodySpec change(UUID reservationId, String action) {
    return prepare(
        HttpMethod.POST, RESERVE, "/internal/v1/reservations/{id}/" + action, reservationId);
  }

  private RestClient.RequestBodySpec prepare(
      HttpMethod method, String permission, String path, Object... variables) {
    return http.method(method)
        .uri(path, variables)
        .headers(headers -> headers.setBearerAuth(tokens.create(permission)));
  }

  private static <T> T ask(Supplier<T> request) {
    if (TransactionSynchronizationManager.isActualTransactionActive()) {
      throw new IllegalStateException("Call the inventory service outside a database transaction");
    }
    try {
      return request.get();
    } catch (ResourceAccessException | HttpServerErrorException e) {
      throw new UnavailableException("The inventory does not answer. Try again soon.", e);
    }
  }
}
