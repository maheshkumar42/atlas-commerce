import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.math.BigDecimal;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadLocalRandom;
import java.util.stream.Collectors;

/**
 * Pretends to be a payment company. It runs as its own program, and forgets everything when it
 * stops. Start it with {@code java payment-simulator/PaymentSimulator.java}.
 *
 * <p>Like real providers, it does the work for each idempotency key only once, and gives the same
 * answer every time. The payment token decides what goes wrong:
 *
 * <ul>
 *   <li>tok_approved: nothing
 *   <li>tok_declined: the bank says no, as for every unknown token
 *   <li>tok_unavailable: the first request fails before any work is done
 *   <li>tok_lost_response: the money is held, but the first answer never arrives
 *   <li>tok_slow: the money is held, but the first answer takes 10 seconds
 *   <li>tok_void_lost, tok_capture_lost, tok_refund_lost: the first answer to that never arrives
 *   <li>tok_capture_declined: the first capture is refused, and a new attempt works
 *   <li>tok_refund_declined: every refund is refused
 * </ul>
 */
public class PaymentSimulator {

  private enum Problem {
    NONE,
    UNAVAILABLE,
    LOST_RESPONSE,
    SLOW
  }

  private static final class Authorization {
    final String id = "auth_" + UUID.randomUUID();
    final String reference;
    final BigDecimal amount;
    final String token;
    String state = "HELD";
    BigDecimal refunded = new BigDecimal("0.00");
    boolean captureRefused;
    Instant updatedAt = Instant.now();

    Authorization(String reference, BigDecimal amount, String token) {
      this.reference = reference;
      this.amount = amount;
      this.token = token;
    }

    String toJson() {
      return """
      {"id": "%s", "reference": "%s", "amount": %s, "state": "%s", "refunded": %s, \
      "updatedAt": "%s"}\
      """
          .formatted(id, reference, amount, state, refunded, updatedAt);
    }
  }

  private record Answer(String request, String json) {}

  private static final Set<String> GOOD_TOKENS =
      Set.of(
          "tok_approved",
          "tok_unavailable",
          "tok_lost_response",
          "tok_slow",
          "tok_void_lost",
          "tok_capture_lost",
          "tok_capture_declined",
          "tok_refund_lost",
          "tok_refund_declined");

  private static final int DELAY_MS = setting("DELAY_MS", 0);
  private static final int FAILURE_PERCENT = setting("FAILURE_PERCENT", 0);
  private static final int LOST_PERCENT = setting("LOST_PERCENT", 0);

  private final Set<String> seenKeys = ConcurrentHashMap.newKeySet();

  // Used only in synchronized methods.
  private final Map<String, Answer> answers = new HashMap<>();
  private final Map<String, Authorization> authorizations = new LinkedHashMap<>();

  public static void main(String[] args) throws IOException {
    var simulator = new PaymentSimulator();
    var server = HttpServer.create(new InetSocketAddress(setting("PORT", 8090)), 0);
    server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
    server.createContext("/v1/authorizations", simulator::handle);
    server.start();
    System.out.println("Payment simulator is listening on port " + server.getAddress().getPort());
  }

  private void handle(HttpExchange exchange) throws IOException {
    try (exchange) {
      Thread.sleep(DELAY_MS);
      if ("GET".equals(exchange.getRequestMethod())) {
        reply(exchange, 200, find(parse(exchange.getRequestURI().getRawQuery())));
        return;
      }
      String key = exchange.getRequestHeaders().getFirst("Idempotency-Key");
      if (key == null) {
        reply(exchange, 400, "{\"error\": \"The Idempotency-Key header is missing\"}");
        return;
      }
      // Either /v1/authorizations, or /v1/authorizations/{id}/{action}.
      String path = exchange.getRequestURI().getPath();
      String[] parts = path.split("/");
      String id = parts.length == 5 ? parts[3] : null;
      String action = parts.length == 5 ? parts[4] : "authorize";
      var body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
      if (!parse(body).keySet().containsAll(requiredFields(action))) {
        reply(exchange, 400, "{\"error\": \"Fields are missing\"}");
        return;
      }

      Problem problem =
          chooseProblem(key, action, id == null ? parse(body).get("token") : tokenOf(id));
      if (problem == Problem.UNAVAILABLE) {
        reply(exchange, 503, "{\"error\": \"Try again later\"}");
        return;
      }
      Answer answer = answerOnce(key, path + body, action, id, parse(body));
      if (problem == Problem.LOST_RESPONSE) {
        return; // Closes the connection without an answer.
      }
      if (problem == Problem.SLOW) {
        Thread.sleep(10_000);
      }
      if (answer.request().equals(path + body)) {
        reply(exchange, 200, answer.json());
      } else {
        reply(exchange, 422, "{\"error\": \"This key was used for another request\"}");
      }
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }

  private static Set<String> requiredFields(String action) {
    return switch (action) {
      case "authorize" -> Set.of("reference", "amount", "token");
      case "refund" -> Set.of("amount");
      default -> Set.of();
    };
  }

  private Problem chooseProblem(String key, String action, String token) {
    if (ThreadLocalRandom.current().nextInt(100) < FAILURE_PERCENT) {
      return Problem.UNAVAILABLE;
    }
    if (ThreadLocalRandom.current().nextInt(100) < LOST_PERCENT) {
      return Problem.LOST_RESPONSE;
    }
    if (!seenKeys.add(key) || token == null) {
      return Problem.NONE;
    }
    if (!action.equals("authorize")) {
      return token.equals("tok_" + action + "_lost") ? Problem.LOST_RESPONSE : Problem.NONE;
    }
    return switch (token) {
      case "tok_unavailable" -> Problem.UNAVAILABLE;
      case "tok_lost_response" -> Problem.LOST_RESPONSE;
      case "tok_slow" -> Problem.SLOW;
      default -> Problem.NONE;
    };
  }

  /** Does the work, unless this key was used before. Then it returns the first answer. */
  private synchronized Answer answerOnce(
      String key, String request, String action, String id, Map<String, String> body) {
    Answer existing = answers.get(key);
    if (existing != null) {
      return existing;
    }
    var found = authorizations.get(id);
    String json =
        switch (action) {
          case "authorize" -> authorize(body);
          case "capture" -> capture(found);
          case "refund" -> refund(found, new BigDecimal(body.get("amount")));
          // Also approves an unknown authorization, because no money is held for it.
          case "void" -> found == null ? approved(id) : cancel(found);
          default -> declined("unknown_action");
        };
    var answer = new Answer(request, json);
    answers.put(key, answer);
    return answer;
  }

  private String authorize(Map<String, String> body) {
    if (!GOOD_TOKENS.contains(body.get("token"))) {
      return declined("card_declined");
    }
    var created =
        new Authorization(
            body.get("reference"), new BigDecimal(body.get("amount")), body.get("token"));
    authorizations.put(created.id, created);
    return approved(created.id);
  }

  private static String capture(Authorization found) {
    if (found == null || !found.state.equals("HELD")) {
      return declined("no_money_held");
    }
    if (found.token.equals("tok_capture_declined") && !found.captureRefused) {
      found.captureRefused = true;
      return declined("bank_refused");
    }
    return changeState(found, "CAPTURED");
  }

  private static String cancel(Authorization found) {
    return found.state.equals("CAPTURED")
        ? declined("already_captured")
        : changeState(found, "VOIDED");
  }

  private static String refund(Authorization found, BigDecimal amount) {
    if (found == null || !found.state.equals("CAPTURED")) {
      return declined("not_captured");
    }
    if (found.token.equals("tok_refund_declined")) {
      return declined("card_closed");
    }
    if (found.refunded.add(amount).compareTo(found.amount) > 0) {
      return declined("more_than_captured");
    }
    found.refunded = found.refunded.add(amount);
    return changeState(found, "CAPTURED");
  }

  private static String changeState(Authorization found, String state) {
    found.state = state;
    found.updatedAt = Instant.now();
    return approved(found.id);
  }

  private static String approved(String id) {
    return "{\"status\": \"APPROVED\", \"id\": \"%s\"}".formatted(id);
  }

  private static String declined(String reason) {
    return "{\"status\": \"DECLINED\", \"reason\": \"%s\"}".formatted(reason);
  }

  private synchronized String tokenOf(String id) {
    var found = authorizations.get(id);
    return found == null ? null : found.token;
  }

  /** Both filters are optional. */
  private synchronized String find(Map<String, String> filters) {
    String reference = filters.get("reference");
    Instant changedSince =
        Instant.parse(filters.getOrDefault("changedSince", "1970-01-01T00:00:00Z"));
    return authorizations.values().stream()
        .filter(found -> reference == null || reference.equals(found.reference))
        .filter(found -> !found.updatedAt.isBefore(changedSince))
        .map(Authorization::toJson)
        .collect(Collectors.joining(", ", "[", "]"));
  }

  private static Map<String, String> parse(String form) {
    var values = new HashMap<String, String>();
    if (form != null && !form.isBlank()) {
      for (String pair : form.split("&")) {
        String[] parts = pair.split("=", 2);
        if (parts.length == 2) {
          values.put(parts[0], URLDecoder.decode(parts[1], StandardCharsets.UTF_8));
        }
      }
    }
    return values;
  }

  private static void reply(HttpExchange exchange, int status, String json) throws IOException {
    byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
    exchange.getResponseHeaders().set("Content-Type", "application/json");
    exchange.sendResponseHeaders(status, bytes.length);
    exchange.getResponseBody().write(bytes);
  }

  private static int setting(String name, int defaultValue) {
    String value = System.getenv("SIMULATOR_" + name);
    return value == null || value.isBlank() ? defaultValue : Integer.parseInt(value);
  }
}
