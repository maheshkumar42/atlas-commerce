package com.atlascommerce;

import static java.nio.charset.StandardCharsets.UTF_8;

import com.nimbusds.jose.crypto.RSASSAVerifier;
import com.nimbusds.jwt.SignedJWT;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Executors;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Behaves like the fulfillment service, once for all tests. It accepts only requests that look like
 * the examples in the folder "contracts".
 *
 * <p>The tests also use it to do the work of the warehouse. A step that is not allowed fails with
 * an {@link IllegalStateException}.
 */
public final class FakeFulfillmentService {

  /** An event as it would arrive from Kafka. The ID stays the same when it is sent again. */
  public record Event(UUID id, String type, String content) {}

  private static final class Shipment {
    String state;
    JsonNode request;
    String tracking = "\"carrier\": null, \"trackingNumber\": null";
    final List<String> updates = new ArrayList<>();
    final List<Event> events = new ArrayList<>();

    void become(String next, String note) {
      state = next;
      updates.add(
          "{\"state\": \"%s\", \"note\": %s, \"happenedAt\": \"2026-12-01T10:00:00Z\"}"
              .formatted(next, note == null ? "null" : "\"" + note + "\""));
    }
  }

  private static final JsonMapper JSON = JsonMapper.shared();
  private static final Map<UUID, Shipment> SHIPMENTS = new HashMap<>();
  private static final Set<String> ANSWERS_TO_LOSE = new HashSet<>();
  private static final HttpServer SERVER = start();

  private FakeFulfillmentService() {}

  public static String url() {
    return "http://localhost:" + SERVER.getAddress().getPort();
  }

  /** From now on, the first answer to each kind of request for this order never arrives. */
  public static synchronized void loseAnswers(UUID orderId) {
    for (String request : List.of("shipment", "release", "cancellation")) {
      ANSWERS_TO_LOSE.add(request + orderId);
    }
  }

  /** Returns null if the order has no shipment. */
  public static synchronized String stateOf(UUID orderId) {
    var shipment = SHIPMENTS.get(orderId);
    return shipment == null ? null : shipment.state;
  }

  /** What the core asked for. */
  public static synchronized JsonNode requestOf(UUID orderId) {
    return SHIPMENTS.get(orderId).request;
  }

  public static synchronized List<Event> eventsOf(UUID orderId) {
    var shipment = SHIPMENTS.get(orderId);
    return shipment == null ? List.of() : List.copyOf(shipment.events);
  }

  public static void pick(UUID orderId) {
    step(orderId, "REQUESTED", "PICKING", null, null);
  }

  public static void pack(UUID orderId) {
    step(orderId, "PICKING", "PACKED", null, "shipment.packed.v1");
  }

  public static synchronized void ship(UUID orderId) {
    step(orderId, "READY_TO_SHIP", "SHIPPED", null, "shipment.shipped.v1");
    SHIPMENTS.get(orderId).tracking = "\"carrier\": \"DHL\", \"trackingNumber\": \"TRACK-1\"";
  }

  public static void deliver(UUID orderId) {
    step(orderId, "SHIPPED", "DELIVERED", null, "shipment.delivered.v1");
  }

  public static void failDelivery(UUID orderId, String reason) {
    step(orderId, "SHIPPED", "DELIVERY_FAILED", reason, "shipment.delivery-failed.v1");
  }

  private static synchronized void step(
      UUID orderId, String from, String to, String note, String event) {
    var shipment = SHIPMENTS.get(orderId);
    if (shipment == null || !shipment.state.equals(from)) {
      throw new IllegalStateException("The shipment is " + stateOf(orderId) + ", not " + from);
    }
    shipment.become(to, note);
    if (event != null) {
      var example = Contracts.event(event).get("content");
      shipment.events.add(
          new Event(
              UUID.randomUUID(),
              event,
              example.toString().replace(example.get("orderId").asString(), orderId.toString())));
    }
  }

  private static HttpServer start() {
    try {
      var server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
      server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
      server.createContext("/", FakeFulfillmentService::handle);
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
      // For example, /internal/v1/orders/{id}/shipment/release.
      String path = exchange.getRequestURI().getPath();
      String method = exchange.getRequestMethod();
      String[] parts = path.split("/");
      String action = parts[parts.length - 1];
      UUID orderId = UUID.fromString(parts[4]);
      var contract =
          Contracts.http(
              method.equals("GET")
                  ? "order-shipment"
                  : action.equals("shipment") ? "shipment-request" : "shipment-" + action);
      byte[] request = exchange.getRequestBody().readAllBytes();
      if (!isAllowed(exchange, contract.get("permission").asString())) {
        status = 403;
      } else if (!method.equals(contract.get("method").asString())
          || !path.equals(contract.get("path").asString().replace("{id}", orderId.toString()))
          || !hasRightShape(request, contract.get("request"))) {
        status = 400;
      } else if (method.equals("GET")) {
        body = find(orderId);
        status = body.isEmpty() ? 404 : 200;
      } else {
        status = change(action, orderId, request);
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

  private static boolean isAllowed(HttpExchange exchange, String permission) throws Exception {
    String token = exchange.getRequestHeaders().getFirst("Authorization").replace("Bearer ", "");
    var jwt = SignedJWT.parse(token);
    return jwt.verify(new RSASSAVerifier(TestTokens.KEY.toRSAPublicKey()))
        && jwt.getJWTClaimsSet().getStringListClaim("permissions").equals(List.of(permission));
  }

  private static boolean hasRightShape(byte[] request, JsonNode example) {
    return example == null
        ? request.length == 0
        : Contracts.shape(JSON.readTree(request)).equals(Contracts.shape(example));
  }

  private static synchronized String find(UUID orderId) {
    var shipment = SHIPMENTS.get(orderId);
    return shipment == null
        ? ""
        : "{\"state\": \"%s\", %s, \"updates\": [%s]}"
            .formatted(shipment.state, shipment.tracking, String.join(",", shipment.updates));
  }

  private static synchronized int change(String action, UUID orderId, byte[] request) {
    var shipment = SHIPMENTS.get(orderId);
    boolean allowed =
        switch (action) {
          case "shipment" -> {
            if (shipment == null) {
              shipment = create(orderId, "REQUESTED");
              shipment.request = JSON.readTree(request);
            }
            yield true;
          }
          case "release" -> {
            if (shipment != null && shipment.state.equals("PACKED")) {
              shipment.become("READY_TO_SHIP", null);
            }
            yield shipment != null
                && !List.of("REQUESTED", "PICKING", "CANCELLED").contains(shipment.state);
          }
          case "cancellation" -> {
            if (shipment == null) {
              shipment = create(orderId, "CANCELLED");
            } else if (List.of("REQUESTED", "PICKING", "PACKED").contains(shipment.state)) {
              shipment.become("CANCELLED", null);
            }
            yield shipment.state.equals("CANCELLED");
          }
          default -> throw new IllegalArgumentException(action);
        };
    if (!allowed) {
      return 409;
    }
    return ANSWERS_TO_LOSE.remove(action + orderId) ? 503 : 204;
  }

  private static Shipment create(UUID orderId, String state) {
    var shipment = new Shipment();
    shipment.become(state, null);
    SHIPMENTS.put(orderId, shipment);
    return shipment;
  }
}
