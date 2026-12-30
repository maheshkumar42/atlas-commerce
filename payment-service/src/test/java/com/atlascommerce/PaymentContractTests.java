package com.atlascommerce;

import static org.assertj.core.api.Assertions.assertThat;

import com.atlascommerce.payments.PaymentEvent;
import com.atlascommerce.platform.Money;
import com.nimbusds.jose.jwk.RSAKey;
import java.math.BigDecimal;
import java.time.Duration;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;
import tools.jackson.databind.json.JsonMapper;

/** Protects those who call this service or read its events, and decides who may call it. */
@SpringBootTest
@AutoConfigureMockMvc
@Import(PaymentServiceTestConfiguration.class)
class PaymentContractTests {

  private static final UUID ORDER = new UUID(0, 1);
  private static final Money AMOUNT = Money.usd(new BigDecimal("49.10"));

  @Autowired private MockMvcTester mvc;
  @Autowired private JsonMapper json;

  @Autowired
  @Qualifier("requestMappingHandlerMapping")
  private RequestMappingHandlerMapping endpoints;

  private static Stream<PaymentEvent> events() {
    return Stream.of(
        new PaymentEvent.Authorized(ORDER, AMOUNT),
        new PaymentEvent.Declined(ORDER, AMOUNT),
        new PaymentEvent.Captured(ORDER, AMOUNT),
        new PaymentEvent.CaptureFailed(ORDER, AMOUNT),
        new PaymentEvent.Voided(ORDER, AMOUNT),
        new PaymentEvent.Refunded(ORDER, new UUID(0, 2), AMOUNT));
  }

  @ParameterizedTest
  @MethodSource("events")
  void eventsKeepTheirForm(PaymentEvent event) {
    var contract = Contracts.event(event.type());

    // As text, so that the order of the fields and the form of the values count too.
    assertThat(json.readTree(json.writeValueAsString(event)).toString())
        .isEqualTo(contract.get("content").toString());
    assertThat(event.topic()).isEqualTo(contract.get("topic").asString());
    assertThat(event.key()).isEqualTo(ORDER);
  }

  @Test
  void everyEventHasAContract() {
    assertThat(events().map(Object::getClass))
        .containsExactlyInAnyOrder(PaymentEvent.class.getPermittedSubclasses());
  }

  /** The answers of one payment from start to end. */
  @Test
  void answersAsPromised() {
    var order = UUID.randomUUID();
    assertThat(answerTo("payment-authorization", order)).isEqualTo("{\"status\":\"AUTHORIZED\"}");
    assertThat(answerTo("payment-capture", order)).isEqualTo("{\"status\":\"CAPTURED\"}");
    assertThat(answerTo("payment-refund", order)).isEmpty();
    assertThat(PaymentSimulatorProcess.recordsOf(order.toString())).contains("\"refunded\": 49.10");
    assertThat(call("payment-cancellation", order, TestTokens.KEY, "payments:process"))
        .as("the money was already taken")
        .hasStatus(409);

    var other = UUID.randomUUID();
    answerTo("payment-authorization", other);
    assertThat(answerTo("payment-cancellation", other)).isEqualTo("{\"released\":true}");
    assertThat(call("payment-capture", UUID.randomUUID(), TestTokens.KEY, "payments:process"))
        .hasStatus(404);
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "payment-authorization",
        "payment-capture",
        "payment-cancellation",
        "payment-refund"
      })
  void onlyTheCoreMayMoveMoney(String name) {
    var order = UUID.randomUUID();

    assertThat(call(name, order, TestTokens.KEY, "payments:manage")).hasStatus(403);
    assertThat(call(name, order, TestTokens.newKey(), "payments:process")).hasStatus(401);
    assertThat(PaymentSimulatorProcess.recordsOf(order.toString())).isEqualTo("[]");
  }

  @Test
  void everyEndpointDeclaresWhoMayCallIt() {
    assertThat(endpoints.getHandlerMethods().values())
        .filteredOn(method -> method.getBeanType().getName().startsWith("com.atlascommerce"))
        .isNotEmpty()
        .allMatch(method ->
            method.hasMethodAnnotation(PreAuthorize.class)
                || AnnotatedElementUtils.hasAnnotation(method.getBeanType(), PreAuthorize.class));
  }

  @ParameterizedTest
  @CsvSource({
    "GET,  /payments,                        payments:manage",
    "GET,  /payments/{id},                   payments:manage",
    "POST, /payments/{id}/refunds,           payments:manage",
    "GET,  /payment-reconciliations,         payments:manage",
    "GET,  /payment-reconciliations/{id},    payments:manage",
    "POST, /payment-reconciliations,         payments:manage",
    "GET,  /services/payments/events/status, events:manage",
    "GET,  /services/payments/audit-entries, audit:read",
  })
  void peopleNeedTheRightPermission(String method, String path, String permission) {
    assertThat(status(method, path, permission)).isIn(200, 201, 404);
    assertThat(status(method, path, "payments:process")).isEqualTo(403);
    assertThat(status(method, path, "orders:manage")).isEqualTo(403);
  }

  private int status(String method, String path, String permission) {
    return exchange(
            HttpMethod.valueOf(method),
            "/api/v1" + path.replace("{id}", UUID.randomUUID().toString()),
            "{\"amount\": 1, \"reason\": \"Test\"}",
            TestTokens.KEY,
            permission)
        .getResponse()
        .getStatus();
  }

  private String answerTo(String name, UUID order) {
    var result = call(name, order, TestTokens.KEY, "payments:process");
    assertThat(result).hasStatus2xxSuccessful();
    String body = new String(result.getResponse().getContentAsByteArray());
    var promised = Contracts.http(name).get("answer");
    if (promised != null) {
      assertThat(Contracts.shape(json.readTree(body))).isEqualTo(Contracts.shape(promised));
    }
    return body;
  }

  private MvcTestResult call(String name, UUID order, RSAKey key, String permission) {
    var contract = Contracts.http(name);
    return exchange(
        HttpMethod.valueOf(contract.get("method").asString()),
        contract.get("path").asString().replace("{id}", order.toString()),
        contract.get("request").toString(),
        key,
        permission);
  }

  private MvcTestResult exchange(
      HttpMethod method, String path, String body, RSAKey key, String permission) {
    return mvc.method(method)
        .uri(path)
        .header("Idempotency-Key", UUID.randomUUID())
        .header(
            "Authorization",
            "Bearer "
                + TestTokens.create(
                    key, "atlas-commerce", "test", Duration.ofMinutes(5), permission))
        .contentType(MediaType.APPLICATION_JSON)
        .content(body)
        .exchange();
  }
}
