package com.atlascommerce;

import static java.nio.charset.StandardCharsets.UTF_8;

import com.nimbusds.jose.jwk.JWKSet;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.time.Duration;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Behaves like the identity service, once for all tests: it publishes the key and lets the core
 * sign in. It accepts only requests that look like the example in the folder "contracts".
 */
final class FakeIdentityService {

  private static final JsonNode SIGN_IN = Contracts.http("service-token-limited");
  private static final HttpServer SERVER = start();

  private FakeIdentityService() {}

  static String url() {
    return "http://localhost:" + SERVER.getAddress().getPort();
  }

  private static HttpServer start() {
    try {
      var server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
      server.createContext(
          "/.well-known/jwks.json",
          exchange -> send(exchange, 200, new JWKSet(TestTokens.KEY).toString(true)));
      server.createContext(SIGN_IN.get("path").asString(), FakeIdentityService::signIn);
      server.start();
      return server;
    } catch (IOException e) {
      throw new IllegalStateException(e);
    }
  }

  private static void signIn(HttpExchange exchange) throws IOException {
    var request = JsonMapper.shared().readTree(exchange.getRequestBody().readAllBytes());
    boolean correct =
        Contracts.shape(request).equals(Contracts.shape(SIGN_IN.get("request")))
            && request.get("service").asString().equals("core")
            && request.get("secret").asString().equals("test-only-secret");
    if (!correct) {
      send(exchange, 401, "{}");
      return;
    }
    String[] permissions =
        request.get("permissions").valueStream().map(JsonNode::asString).toArray(String[]::new);
    String token =
        TestTokens.create(
            TestTokens.KEY, "atlas-commerce", "core", Duration.ofMinutes(10), permissions);
    send(exchange, 200, SIGN_IN.get("answer").toString().replace("header.claims.signature", token));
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
