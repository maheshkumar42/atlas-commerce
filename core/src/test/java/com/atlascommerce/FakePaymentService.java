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
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Behaves like the payment service, once for all tests. It accepts only requests that look like the
 * examples in the folder "contracts".
 *
 * <p>The payment tokens mean the same as in the payment simulator. When an answer gets lost, the
 * result is UNKNOWN, and the next request finds out what happened.
 */
public final class FakePaymentService {

  private static final class Payment {
    final String amount;
    final String token;

    /** What the provider would show, or null if it never held the money. */
    String money;

    boolean cancelled;
    boolean declined;
    boolean problemHappened;
    String refusedAttempt;
    final List<String> refunds = new ArrayList<>();

    Payment(String amount, String token) {
      this.amount = amount;
      this.token = token;
    }

    /** Returns true only once, and only for this token. */
    boolean goesWrong(String problem) {
      if (problemHappened || !token.equals(problem)) {
        return false;
      }
      problemHappened = true;
      return true;
    }
  }

  private static final JsonMapper JSON = JsonMapper.shared();
  private static final Map<String, Payment> PAYMENTS = new HashMap<>();
  private static final HttpServer SERVER = start();

  private FakePaymentService() {}

  public static String url() {
    return "http://localhost:" + SERVER.getAddress().getPort();
  }

  /** Returns what the provider would know about an order, such as "[49.19 HELD]". */
  public static synchronized String moneyOf(String orderId) {
    var payment = PAYMENTS.get(orderId);
    return payment == null || payment.money == null
        ? "[]"
        : "[" + payment.amount + " " + payment.money + "]";
  }

  public static synchronized List<String> refundsOf(String orderId) {
    return List.copyOf(PAYMENTS.get(orderId).refunds);
  }

  private static HttpServer start() {
    try {
      var server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
      server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
      server.createContext("/", FakePaymentService::handle);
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
      // For example, /internal/v1/payments/{id}/capture.
      String path = exchange.getRequestURI().getPath();
      String[] parts = path.split("/");
      String action = parts[parts.length - 1];
      String orderId = parts[parts.length - 2];
      var contract = Contracts.http("payment-" + action);
      var request = JSON.readTree(exchange.getRequestBody().readAllBytes());
      if (!isAllowed(exchange, contract.get("permission").asString())) {
        status = 403;
      } else if (!exchange.getRequestMethod().equals(contract.get("method").asString())
          || !path.equals(contract.get("path").asString().replace("{id}", orderId))
          || !Contracts.shape(request).equals(Contracts.shape(contract.get("request")))) {
        status = 400;
      } else {
        String answer = answer(action, orderId, request);
        status = answer == null ? 409 : answer.isEmpty() ? 204 : 200;
        body = answer == null ? "" : answer;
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

  private static synchronized String answer(String action, String orderId, JsonNode request) {
    return switch (action) {
      case "authorization" -> {
        var payment =
            PAYMENTS.computeIfAbsent(
                orderId, id -> new Payment(amount(request), request.get("token").asString()));
        yield status(authorize(payment));
      }
      case "capture" -> {
        String result = capture(PAYMENTS.get(orderId), request.get("attempt").asString());
        yield result == null ? null : status(result);
      }
      case "cancellation" -> {
        var payment = PAYMENTS.computeIfAbsent(orderId, id -> new Payment(amount(request), "none"));
        yield payment.money != null && payment.money.equals("CAPTURED")
            ? null
            : "{\"released\": " + cancel(payment) + "}";
      }
      case "refund" -> {
        var payment = PAYMENTS.get(orderId);
        if (payment.refunds.isEmpty()) {
          payment.refunds.add(payment.amount);
        }
        yield "";
      }
      default -> throw new IllegalArgumentException(action);
    };
  }

  private static String authorize(Payment payment) {
    if (payment.cancelled) {
      return "CANCELLED";
    }
    if (payment.declined || payment.token.equals("tok_declined")) {
      payment.declined = true;
      return "DECLINED";
    }
    if (payment.goesWrong("tok_unavailable")) {
      return "UNKNOWN";
    }
    if (payment.money == null) {
      payment.money = "HELD";
    }
    return payment.goesWrong("tok_lost_response") ? "UNKNOWN" : "AUTHORIZED";
  }

  private static String capture(Payment payment, String attempt) {
    if (payment.cancelled) {
      return "CANCELLED";
    }
    if (payment.money == null) {
      return null;
    }
    if (attempt.equals(payment.refusedAttempt) || payment.goesWrong("tok_capture_declined")) {
      payment.refusedAttempt = attempt;
      return "DECLINED";
    }
    payment.money = "CAPTURED";
    return payment.goesWrong("tok_capture_lost") ? "UNKNOWN" : "CAPTURED";
  }

  private static boolean cancel(Payment payment) {
    payment.cancelled = true;
    if (payment.money != null) {
      payment.money = "VOIDED";
    }
    return !payment.goesWrong("tok_void_lost");
  }

  private static String amount(JsonNode request) {
    return request.at("/amount/amount").decimalValue().setScale(2).toPlainString();
  }

  private static String status(String status) {
    return "{\"status\": \"" + status + "\"}";
  }
}
