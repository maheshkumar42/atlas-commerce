package com.atlascommerce;

import static java.nio.charset.StandardCharsets.UTF_8;

import com.nimbusds.jose.jwk.JWKSet;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Answers like the identity service, with the examples in the folder "contracts". It also plays the
 * fulfillment service, at another address.
 */
public class FakeServices {

  private static final JsonNode SIGN_IN = Contracts.http("service-token-limited");
  private static final JsonNode EMAIL = Contracts.http("customer-email");
  private static final JsonNode SHIPMENT = Contracts.http("order-shipment");

  private final HttpServer server;
  private final Map<String, String> emails = new ConcurrentHashMap<>();
  private final AtomicInteger signIns = new AtomicInteger();

  private volatile boolean broken;
  private volatile boolean rejectingTokens;

  FakeServices() throws IOException {
    server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
    server.createContext("/", this::answer);
    server.start();
  }

  public String url() {
    return "http://localhost:" + server.getAddress().getPort();
  }

  public String fulfillmentUrl() {
    return url() + "/fulfillment";
  }

  /** Every customer has the email from the contract, except those that are added here. */
  public void addCustomer(Object id, String email) {
    emails.put(id.toString(), email);
  }

  public void setBroken(boolean broken) {
    this.broken = broken;
  }

  /** As after a change of the key. */
  public void setRejectingTokens(boolean rejectingTokens) {
    this.rejectingTokens = rejectingTokens;
  }

  public int signIns() {
    return signIns.get();
  }

  private void answer(HttpExchange exchange) throws IOException {
    String path = exchange.getRequestURI().getPath();
    if (broken) {
      send(exchange, 500, "{}");
    } else if (path.equals("/.well-known/jwks.json")) {
      send(exchange, 200, new JWKSet(TestTokens.KEY).toString(true));
    } else if (path.equals(SIGN_IN.get("path").asString())) {
      signIn(exchange);
    } else {
      String token = exchange.getRequestHeaders().getFirst("Authorization");
      String id = path.replaceAll(".*/(.{36})/.*", "$1");
      if (rejectingTokens || token == null || !token.startsWith("Bearer ey")) {
        send(exchange, 401, "{}");
      } else if (path.equals(EMAIL.get("path").asString().replace("{id}", id))) {
        String example = EMAIL.get("answer").toString();
        send(
            exchange,
            200,
            example.replace("ana@example.com", emails.getOrDefault(id, "ana@example.com")));
      } else if (path.equals(
          "/fulfillment" + SHIPMENT.get("path").asString().replace("{id}", id))) {
        send(exchange, 200, SHIPMENT.get("answer").toString());
      } else {
        send(exchange, 404, "{}");
      }
    }
  }

  private void signIn(HttpExchange exchange) throws IOException {
    signIns.incrementAndGet();
    var request = JsonMapper.shared().readTree(exchange.getRequestBody().readAllBytes());
    var example = SIGN_IN.get("request");
    boolean correct =
        Contracts.shape(request).equals(Contracts.shape(example))
            && request.get("service").equals(example.get("service"))
            && request.get("secret").equals(example.get("secret"));
    String token =
        TestTokens.create(
            TestTokens.KEY, "atlas-commerce", "notification-service", Duration.ofMinutes(5));
    send(
        exchange,
        correct ? 200 : 401,
        SIGN_IN.get("answer").toString().replace("header.claims.signature", token));
  }

  private static void send(HttpExchange exchange, int status, String json) throws IOException {
    byte[] bytes = json.getBytes(UTF_8);
    exchange.getResponseHeaders().add("Content-Type", "application/json");
    exchange.sendResponseHeaders(status, bytes.length);
    try (var body = exchange.getResponseBody()) {
      body.write(bytes);
    }
  }
}
