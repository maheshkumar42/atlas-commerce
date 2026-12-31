package com.atlascommerce;

import static java.nio.charset.StandardCharsets.UTF_8;

import com.atlascommerce.catalog.CatalogProduct;
import com.atlascommerce.platform.Money;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.math.BigDecimal;
import java.net.InetSocketAddress;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import org.springframework.web.util.UriComponentsBuilder;
import tools.jackson.databind.json.JsonMapper;

/**
 * Behaves like the catalog service, once for all tests. It accepts only requests that look like the
 * example in the folder "contracts".
 */
public final class FakeCatalogService {

  private record Products(List<CatalogProduct> products) {}

  private static final JsonMapper JSON = JsonMapper.shared();
  private static final Map<String, CatalogProduct> PRODUCTS = new ConcurrentHashMap<>();
  private static final Set<String> BROKEN = ConcurrentHashMap.newKeySet();
  private static final HttpServer SERVER = start();

  private FakeCatalogService() {}

  public static String url() {
    return "http://localhost:" + SERVER.getAddress().getPort();
  }

  /** Adds a product, or replaces it. */
  public static void sell(String sku, String name, String price) {
    PRODUCTS.put(sku, new CatalogProduct(sku, name, Money.usd(new BigDecimal(price)), true));
  }

  public static void stopSelling(String sku) {
    PRODUCTS.computeIfPresent(
        sku, (key, old) -> new CatalogProduct(sku, old.name(), old.price(), false));
  }

  /** While it is broken, every request for this product fails. */
  public static void setBroken(String sku, boolean broken) {
    if (broken) {
      BROKEN.add(sku);
    } else {
      BROKEN.remove(sku);
    }
  }

  private static HttpServer start() {
    try {
      var server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
      server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
      server.createContext("/", FakeCatalogService::handle);
      server.start();
      return server;
    } catch (IOException e) {
      throw new IllegalStateException(e);
    }
  }

  private static void handle(HttpExchange exchange) throws IOException {
    int status = 500;
    String body = "";
    try {
      var contract = Contracts.http("products");
      var uri = UriComponentsBuilder.fromUri(exchange.getRequestURI()).build();
      List<String> skus = uri.getQueryParams().getOrDefault("sku", List.of());
      String path = contract.get("path").asString().replaceFirst("\\?.*", "");
      if (!FakeFulfillmentService.isAllowed(exchange, contract.get("permission").asString())) {
        status = 403;
      } else if (!exchange.getRequestMethod().equals(contract.get("method").asString())
          || !exchange.getRequestURI().getPath().equals(path)
          || !uri.getQueryParams().keySet().equals(Set.of("sku"))) {
        status = 400;
      } else if (skus.stream().anyMatch(BROKEN::contains)) {
        status = 503;
      } else {
        status = 200;
        body = answer(skus);
      }
    } catch (Exception e) {
      body = e.toString();
    }
    exchange.getResponseHeaders().add("Content-Type", "application/json");
    byte[] bytes = body.getBytes(UTF_8);
    exchange.sendResponseHeaders(status, bytes.length == 0 ? -1 : bytes.length);
    try (var output = exchange.getResponseBody()) {
      output.write(bytes);
    }
  }

  private static String answer(List<String> skus) {
    var found = skus.stream().map(PRODUCTS::get).filter(Objects::nonNull).toList();
    String answer = JSON.writeValueAsString(new Products(found));
    var promised = Contracts.shape(Contracts.http("products").get("answer"));
    if (!found.isEmpty() && !Contracts.shape(JSON.readTree(answer)).equals(promised)) {
      throw new IllegalStateException("This is not what the contract promises: " + answer);
    }
    return answer;
  }
}
