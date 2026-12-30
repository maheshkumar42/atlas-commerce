import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.math.BigDecimal;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.Collection;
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
 *   <li>tok_void_lost: the money is held, but the first answer to the void never arrives
 * </ul>
 */
public class PaymentSimulator {

  private enum Problem {
    NONE,
    UNAVAILABLE,
    LOST_RESPONSE,
    SLOW
  }

  private record Authorization(String id, String reference, BigDecimal amount, String token) {}

  private record Answer(String request, String json) {}

  private static final Set<String> GOOD_TOKENS =
      Set.of("tok_approved", "tok_unavailable", "tok_lost_response", "tok_slow", "tok_void_lost");

  private static final Set<String> REQUIRED_FIELDS = Set.of("reference", "amount", "token");

  private static final int DELAY_MS = setting("DELAY_MS", 0);
  private static final int FAILURE_PERCENT = setting("FAILURE_PERCENT", 0);
  private static final int LOST_PERCENT = setting("LOST_PERCENT", 0);

  private final Set<String> seenKeys = ConcurrentHashMap.newKeySet();

  // Used only in synchronized methods.
  private final Map<String, Answer> answers = new HashMap<>();
  private final Map<String, Authorization> authorizations = new LinkedHashMap<>();
  private final Map<String, String> states = new HashMap<>();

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
        reply(exchange, 200, find(parse(exchange.getRequestURI().getRawQuery()).get("reference")));
        return;
      }
      String key = exchange.getRequestHeaders().getFirst("Idempotency-Key");
      if (key == null) {
        reply(exchange, 400, "{\"error\": \"The Idempotency-Key header is missing\"}");
        return;
      }
      String path = exchange.getRequestURI().getPath();
      var body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
      if (!path.endsWith("/void") && !parse(body).keySet().containsAll(REQUIRED_FIELDS)) {
        reply(exchange, 400, "{\"error\": \"Fields are missing\"}");
        return;
      }

      Problem problem = chooseProblem(key, path, parse(body));
      if (problem == Problem.UNAVAILABLE) {
        reply(exchange, 503, "{\"error\": \"Try again later\"}");
        return;
      }
      Answer answer = answerOnce(key, path, body);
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

  private Problem chooseProblem(String key, String path, Map<String, String> body) {
    if (ThreadLocalRandom.current().nextInt(100) < FAILURE_PERCENT) {
      return Problem.UNAVAILABLE;
    }
    if (ThreadLocalRandom.current().nextInt(100) < LOST_PERCENT) {
      return Problem.LOST_RESPONSE;
    }
    if (!seenKeys.add(key)) {
      return Problem.NONE;
    }
    if (path.endsWith("/void")) {
      return "tok_void_lost".equals(tokenOf(authorizationId(path)))
          ? Problem.LOST_RESPONSE
          : Problem.NONE;
    }
    return switch (body.getOrDefault("token", "")) {
      case "tok_unavailable" -> Problem.UNAVAILABLE;
      case "tok_lost_response" -> Problem.LOST_RESPONSE;
      case "tok_slow" -> Problem.SLOW;
      default -> Problem.NONE;
    };
  }

  /** Does the work, unless this key was used before. Then it returns the first answer. */
  private synchronized Answer answerOnce(String key, String path, String body) {
    Answer existing = answers.get(key);
    if (existing != null) {
      return existing;
    }
    String json = path.endsWith("/void") ? cancel(authorizationId(path)) : authorize(parse(body));
    var answer = new Answer(path + body, json);
    answers.put(key, answer);
    return answer;
  }

  private String authorize(Map<String, String> body) {
    String token = body.get("token");
    if (!GOOD_TOKENS.contains(token)) {
      return "{\"status\": \"DECLINED\", \"reason\": \"card_declined\"}";
    }
    String id = "auth_" + UUID.randomUUID();
    var amount = new BigDecimal(body.get("amount"));
    authorizations.put(id, new Authorization(id, body.get("reference"), amount, token));
    states.put(id, "HELD");
    return "{\"status\": \"APPROVED\", \"id\": \"%s\"}".formatted(id);
  }

  /** Also approves an unknown authorization, because no money is held for it. */
  private String cancel(String id) {
    states.replace(id, "VOIDED");
    return "{\"status\": \"APPROVED\", \"id\": \"%s\"}".formatted(id);
  }

  private synchronized String tokenOf(String id) {
    var authorization = authorizations.get(id);
    return authorization == null ? null : authorization.token();
  }

  private synchronized String find(String reference) {
    Collection<Authorization> all = authorizations.values();
    return all.stream()
        .filter(found -> reference == null || reference.equals(found.reference()))
        .map(found ->
            "{\"id\": \"%s\", \"reference\": \"%s\", \"amount\": %s, \"state\": \"%s\"}"
                .formatted(found.id(), found.reference(), found.amount(), states.get(found.id())))
        .collect(Collectors.joining(", ", "[", "]"));
  }

  /** The path is /v1/authorizations/{id}/void. */
  private static String authorizationId(String path) {
    return path.split("/")[3];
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
