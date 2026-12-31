package com.atlascommerce;

import static java.nio.charset.StandardCharsets.UTF_8;

import com.atlascommerce.inventory.StockLevel;
import com.atlascommerce.inventory.StockReservation;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.time.Instant;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Executors;
import org.springframework.web.util.UriComponentsBuilder;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Behaves like the inventory service, once for all tests. It accepts only requests that look like
 * the examples in the folder "contracts".
 *
 * <p>It is simpler than the real one: every product is in one warehouse, and an order has one
 * product.
 */
public final class FakeInventoryService {

  private record Levels(List<StockLevel> levels) {}

  private record Result(boolean held, StockReservation reservation) {}

  private static final class Reservation {
    final UUID id = UUID.randomUUID();
    UUID orderId;
    StockLevel item;
    int quantity;
    String state = "ACTIVE";
    Instant expiresAt = Instant.now().plusSeconds(900);
  }

  private static final JsonMapper JSON = JsonMapper.shared();
  private static final Comparator<StockLevel> ORDER =
      Comparator.comparing(StockLevel::sku).thenComparing(level -> level.warehouseId().toString());
  private static final Map<String, StockLevel> STOCK = new HashMap<>();
  private static final Map<UUID, Reservation> RESERVATIONS = new HashMap<>();
  private static final Set<String> ANSWERS_TO_LOSE = new HashSet<>();
  private static final Set<String> BROKEN = new HashSet<>();
  private static final HttpServer SERVER = start();

  private FakeInventoryService() {}

  public static String url() {
    return "http://localhost:" + SERVER.getAddress().getPort();
  }

  /** Adds units, and creates a warehouse for a new product. */
  public static synchronized void addStock(String sku, int units) {
    var level =
        STOCK.values().stream()
            .filter(item -> item.sku().equals(sku))
            .findFirst()
            .orElseGet(() -> new StockLevel(sku, UUID.randomUUID(), "W-" + sku, "Warehouse", 0, 0));
    change(level, units, 0);
  }

  public static synchronized void setLevel(StockLevel level) {
    STOCK.put(key(level), level);
  }

  /** Removes everything that is not reserved. */
  public static synchronized void sellOut(String sku) {
    var level = find(sku);
    change(level, (int) (level.reserved() - level.onHand()), 0);
  }

  public static synchronized void clear() {
    STOCK.clear();
    BROKEN.clear();
  }

  /** Units on hand, and units reserved. */
  public static synchronized String unitsOf(String sku) {
    return find(sku).onHand() + " " + find(sku).reserved();
  }

  public static synchronized int reservedUnits(String sku) {
    return (int) find(sku).reserved();
  }

  /** Units that this order holds only until its reservation expires. */
  public static synchronized int unconfirmedUnits(UUID orderId) {
    return RESERVATIONS.values().stream()
        .filter(held -> held.orderId.equals(orderId) && held.state.equals("ACTIVE"))
        .mapToInt(held -> held.quantity)
        .sum();
  }

  public static synchronized String stateOf(UUID reservationId) {
    return RESERVATIONS.get(reservationId).state;
  }

  /** Ends the 15 minutes of this order now. Only an active reservation can expire. */
  public static synchronized void expireReservation(UUID orderId) {
    RESERVATIONS.values().stream()
        .filter(held -> held.orderId.equals(orderId) && held.state.equals("ACTIVE"))
        .forEach(held -> end(held, "EXPIRED", 0));
  }

  /** From now on, the first answer to each kind of request for this product never arrives. */
  public static synchronized void loseAnswers(String sku) {
    for (String action : List.of("reservation", "confirmation", "release", "consumption")) {
      ANSWERS_TO_LOSE.add(action + sku);
    }
  }

  /** While it is broken, every request that needs this product fails. */
  public static synchronized void setBroken(String sku, boolean broken) {
    if (broken) {
      BROKEN.add(sku);
    } else {
      BROKEN.remove(sku);
    }
  }

  private static StockLevel find(String sku) {
    return STOCK.values().stream()
        .filter(item -> item.sku().equals(sku))
        .findFirst()
        .orElseThrow(() -> new IllegalStateException("There was never any " + sku));
  }

  private static String key(StockLevel level) {
    return level.sku() + " " + level.warehouseId();
  }

  private static void change(StockLevel item, int onHand, int reserved) {
    var now = STOCK.getOrDefault(key(item), item);
    setLevel(
        new StockLevel(
            now.sku(),
            now.warehouseId(),
            now.warehouseCode(),
            now.warehouseName(),
            now.onHand() + onHand,
            now.reserved() + reserved));
  }

  private static void end(Reservation held, String state, int unitsThatLeft) {
    held.state = state;
    change(held.item, -unitsThatLeft, -held.quantity);
  }

  private static HttpServer start() {
    try {
      var server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
      server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
      server.createContext("/", FakeInventoryService::handle);
      server.start();
      return server;
    } catch (IOException e) {
      throw new IllegalStateException(e);
    }
  }

  private record Answer(int status, String body) {}

  private static void handle(HttpExchange exchange) throws IOException {
    Answer answer;
    try {
      answer = answer(exchange);
    } catch (Exception e) {
      answer = new Answer(500, e.toString());
    }
    exchange.getResponseHeaders().add("Content-Type", "application/json");
    byte[] bytes = answer.body().getBytes(UTF_8);
    exchange.sendResponseHeaders(answer.status(), bytes.length == 0 ? -1 : bytes.length);
    try (var output = exchange.getResponseBody()) {
      output.write(bytes);
    }
  }

  private static Answer answer(HttpExchange exchange) throws Exception {
    // For example, /internal/v1/reservations/{id}/release.
    String path = exchange.getRequestURI().getPath();
    String[] parts = path.split("/");
    String action = parts[parts.length - 1];
    var contract =
        Contracts.http(
            switch (action) {
              case "stock-levels" -> "stock-levels";
              case "reservation" -> "stock-reservation";
              case "confirmation", "release", "consumption" -> "reservation-" + action;
              default -> "reservation";
            });
    byte[] request = exchange.getRequestBody().readAllBytes();
    if (!FakeFulfillmentService.isAllowed(exchange, contract.get("permission").asString())) {
      return new Answer(403, "");
    }
    String expected = contract.get("path").asString();
    if (!exchange.getRequestMethod().equals(contract.get("method").asString())
        || !path.equals(parts.length > 4 ? expected.replace("{id}", parts[4]) : expected)
        || !hasRightShape(request, contract.get("request"))) {
      return new Answer(400, "");
    }
    return switch (action) {
      case "stock-levels" -> findLevels(exchange);
      case "reservation" -> reserve(UUID.fromString(parts[4]), JSON.readTree(request));
      default -> use(UUID.fromString(parts[4]), action);
    };
  }

  private static boolean hasRightShape(byte[] request, JsonNode example) {
    return example == null
        ? request.length == 0
        : Contracts.shape(JSON.readTree(request)).equals(Contracts.shape(example));
  }

  private static synchronized Answer findLevels(HttpExchange exchange) {
    if (STOCK.values().stream().anyMatch(level -> BROKEN.contains(level.sku()))) {
      return new Answer(503, "");
    }
    var parameters =
        UriComponentsBuilder.fromUri(exchange.getRequestURI())
            .build()
            .getQueryParams()
            .toSingleValueMap();
    int limit = Integer.parseInt(parameters.get("limit"));
    String afterSku = parameters.get("afterSku");
    var levels = STOCK.values().stream().sorted(ORDER);
    if (afterSku != null) {
      var last =
          new StockLevel(
              afterSku, UUID.fromString(parameters.get("afterWarehouseId")), null, null, 0, 0);
      levels = levels.filter(level -> ORDER.compare(level, last) > 0);
    }
    return promised("stock-levels", new Levels(levels.limit(limit).toList()));
  }

  private static synchronized Answer reserve(UUID orderId, JsonNode request) {
    var item = request.at("/items/0");
    String sku = item.get("sku").asString();
    int quantity = item.get("quantity").asInt();
    if (BROKEN.contains(sku)) {
      return new Answer(503, "");
    }
    var existing =
        RESERVATIONS.values().stream()
            .filter(held -> held.orderId.equals(orderId))
            .filter(held -> !List.of("EXPIRED", "RELEASED").contains(held.state))
            .findFirst();
    if (existing.isPresent()) {
      return afterLosing(
          "reservation",
          sku,
          promised("stock-reservation", new Result(true, view(existing.get()))));
    }
    var level = find(sku);
    if (level.onHand() - level.reserved() < quantity) {
      return promised("stock-reservation-sold-out", new Result(false, null));
    }
    var held = new Reservation();
    held.orderId = orderId;
    held.item = level;
    held.quantity = quantity;
    RESERVATIONS.put(held.id, held);
    change(level, 0, quantity);
    return afterLosing(
        "reservation", sku, promised("stock-reservation", new Result(true, view(held))));
  }

  private static synchronized Answer use(UUID id, String action) {
    var held = RESERVATIONS.get(id);
    if (held == null) {
      return new Answer(404, "");
    }
    boolean ended = List.of("EXPIRED", "RELEASED").contains(held.state);
    boolean consumed = held.state.equals("CONSUMED");
    var answer = new Answer(204, "");
    switch (action) {
      case "confirmation" -> {
        if (held.state.equals("ACTIVE")) {
          held.state = "CONFIRMED";
        }
        answer = promised("reservation-confirmation", Map.of("confirmed", !ended));
      }
      case "release" -> {
        if (consumed) {
          return new Answer(409, "");
        }
        if (!ended) {
          end(held, "RELEASED", 0);
        }
      }
      case "consumption" -> {
        if (!consumed && !held.state.equals("CONFIRMED")) {
          return new Answer(409, "");
        }
        if (!consumed) {
          end(held, "CONSUMED", held.quantity);
        }
      }
      default -> {
        return promised("reservation", view(held));
      }
    }
    return afterLosing(action, held.item.sku(), answer);
  }

  private static StockReservation view(Reservation held) {
    return new StockReservation(held.id, held.orderId, held.item.warehouseId(), held.expiresAt);
  }

  private static Answer afterLosing(String action, String sku, Answer answer) {
    return ANSWERS_TO_LOSE.remove(action + sku) ? new Answer(503, "") : answer;
  }

  private static Answer promised(String contract, Object answer) {
    String body = JSON.writeValueAsString(answer);
    var shape = Contracts.shape(Contracts.http(contract).get("answer"));
    boolean empty = answer instanceof Levels levels && levels.levels().isEmpty();
    if (!empty && !Contracts.shape(JSON.readTree(body)).equals(shape)) {
      throw new IllegalStateException("This is not what the contract promises: " + body);
    }
    return new Answer(200, body);
  }
}
