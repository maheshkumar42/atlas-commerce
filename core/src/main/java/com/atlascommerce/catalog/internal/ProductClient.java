package com.atlascommerce.catalog.internal;

import com.atlascommerce.catalog.CatalogProduct;
import com.atlascommerce.catalog.ProductCatalog;
import com.atlascommerce.identity.ServiceTokens;
import com.atlascommerce.platform.ServiceClients;
import com.atlascommerce.platform.UnavailableException;
import java.net.URI;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.client.HttpServerErrorException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.util.UriBuilder;

/**
 * Asks the catalog service.
 *
 * <p>It never answers from an older copy. Without an answer, it throws an {@link
 * UnavailableException}, because a missing answer does not mean that we stopped selling a product.
 */
@Component
class ProductClient implements ProductCatalog {

  private record Products(List<CatalogProduct> products) {}

  private final RestClient http;
  private final ServiceTokens tokens;

  ProductClient(
      @Value("${atlas.catalog-service.url}") URI url,
      @Value("${atlas.catalog-service.timeout}") Duration timeout,
      ServiceTokens tokens) {
    this.http = ServiceClients.builder(url, timeout).build();
    this.tokens = tokens;
  }

  @Override
  public Map<String, CatalogProduct> find(Set<String> skus) {
    if (TransactionSynchronizationManager.isActualTransactionActive()) {
      throw new IllegalStateException("Call the catalog service outside a database transaction");
    }
    if (skus.isEmpty()) {
      return Map.of();
    }
    try {
      return http
          .get()
          .uri(uri -> address(uri, skus))
          .headers(headers -> headers.setBearerAuth(tokens.create("products:read")))
          .retrieve()
          .requiredBody(Products.class)
          .products()
          .stream()
          .collect(Collectors.toMap(CatalogProduct::sku, Function.identity()));
    } catch (ResourceAccessException | HttpServerErrorException e) {
      throw new UnavailableException("The catalog does not answer. Try again soon.", e);
    }
  }

  /** Customers choose the SKUs, so they are variables. This escapes every special character. */
  private static URI address(UriBuilder uri, Set<String> skus) {
    uri.path("/internal/v1/products");
    var values = new HashMap<String, String>();
    for (String sku : skus) {
      String name = "sku" + values.size();
      uri.queryParam("sku", "{" + name + "}");
      values.put(name, sku);
    }
    return uri.build(values);
  }
}
