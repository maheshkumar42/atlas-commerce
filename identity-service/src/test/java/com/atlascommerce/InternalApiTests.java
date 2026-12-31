package com.atlascommerce;

import static org.assertj.core.api.Assertions.assertThat;

import com.atlascommerce.identity.internal.application.UserService;
import com.atlascommerce.identity.internal.domain.Role;
import com.atlascommerce.identity.internal.domain.ServiceAccount;
import com.nimbusds.jwt.SignedJWT;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Protects those who call this service, and decides who may call it. */
@SpringBootTest
@AutoConfigureMockMvc
@Import(IdentityServiceTestConfiguration.class)
class InternalApiTests {

  @Autowired private MockMvcTester mvc;
  @Autowired private UserService users;
  @Autowired private JsonMapper json;

  @Autowired
  @Qualifier("requestMappingHandlerMapping")
  private RequestMappingHandlerMapping endpoints;

  @Test
  void answersAsPromised() {
    var signIn = Contracts.http("service-token");
    var signedIn = signIn(signIn.get("request").toString());
    assertSameShape(signedIn, signIn);
    String token = body(signedIn).get("accessToken").asString();

    String email = "user-" + UUID.randomUUID() + "@example.com";
    var customer = users.register(email, "correct horse battery").id();
    var emailContract = Contracts.http("customer-email");
    var foundEmail = get(emailContract, customer, token);
    assertSameShape(foundEmail, emailContract);
    assertThat(body(foundEmail).get("email").asString()).isEqualTo(email);
  }

  @ParameterizedTest
  @ValueSource(strings = "customer-email")
  void needsExactlyTheRightPermission(String name) {
    var contract = Contracts.http(name);
    var id = UUID.randomUUID();

    assertThat(get(contract, id, tokenWith(contract.get("permission").asString())))
        .hasStatus(HttpStatus.NOT_FOUND);
    assertThat(
            get(
                contract,
                id,
                tokenWith("orders:place", "orders:manage", "shipments:manage", "users:manage")))
        .hasStatus(HttpStatus.FORBIDDEN);
    assertThat(mvc.get().uri(contract.get("path").asString(), id))
        .hasStatus(HttpStatus.UNAUTHORIZED);
  }

  @ParameterizedTest
  @CsvSource({
    "notification-service, wrong",
    "unknown-service,      test-only-secret",
    "NOTIFICATION_SERVICE, test-only-secret",
  })
  void rejectsWrongServices(String service, String secret) {
    assertThat(signIn("{\"service\": \"%s\", \"secret\": \"%s\"}".formatted(service, secret)))
        .hasStatus(HttpStatus.UNAUTHORIZED);
  }

  /** A service passes its token to others, so it must be able to ask for less than it may do. */
  @Test
  void aServiceGetsOnlyWhatItAsksFor() throws Exception {
    var limited = Contracts.http("service-token-limited");
    var signedIn = signIn(limited.get("request").toString());

    assertSameShape(signedIn, limited);
    assertThat(permissions(signedIn)).containsExactly("customers:read");
    assertThat(permissions(signIn(Contracts.http("service-token").get("request").toString())))
        .as("older versions do not say what they need")
        .containsExactlyInAnyOrder("customers:read", "shipments:track");
    assertThat(signIn(limited.get("request").toString().replace("customers:read", "users:manage")))
        .hasStatus(HttpStatus.UNAUTHORIZED);
  }

  /** The services decide with these permissions, so they are as fixed as a contract. */
  @ParameterizedTest
  @CsvSource({
    "CUSTOMER,          orders:place",
    "INVENTORY_MANAGER, catalog:manage stock:manage stock:read",
    "ORDER_MANAGER,     orders:manage reports:read stock:read",
    "WAREHOUSE_MANAGER, shipments:manage stock:read",
    "PAYMENT_ADMIN,     payments:manage reports:read",
    "SYSTEM_ADMIN,      audit:read events:manage users:manage",
  })
  void everyRoleMayDoExactlyThis(Role role, String permissions) {
    assertThat(role.permissions()).containsExactlyInAnyOrder(permissions.split(" "));
  }

  @Test
  void theCoreMayDoExactlyThis() {
    assertThat(ServiceAccount.find("core").orElseThrow().permissions())
        .containsExactlyInAnyOrder(
            "payments:process",
            "shipments:process",
            "shipments:track",
            "products:read",
            "stock:reserve",
            "stock:copy");
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "/auth/register",
        "/auth/login",
        "/auth/refresh",
        "/auth/logout",
        "/auth/password-reset",
        "/auth/password-reset/confirm"
      })
  void nobodyNeedsATokenToSignIn(String path) {
    assertThat(
            mvc.post().uri("/api/v1" + path).contentType(MediaType.APPLICATION_JSON).content("{}"))
        .hasStatus(HttpStatus.BAD_REQUEST);
  }

  @ParameterizedTest
  @CsvSource({
    "GET,  /users/{id},                        users:manage",
    "POST, /users/search,                      users:manage",
    "PUT,  /users/{id}/roles,                  users:manage",
    "POST, /users/{id}/activate,               users:manage",
    "POST, /users/{id}/deactivate,             users:manage",
    "GET,  /services/identity/events/status,   events:manage",
    "GET,  /services/identity/audit-entries,   audit:read",
  })
  void peopleNeedTheRightPermission(String method, String path, String permission) {
    assertThat(status(method, path, permission)).isIn(200, 404);
    assertThat(status(method, path, "customers:read")).isEqualTo(403);
    assertThat(status(method, path, "orders:manage")).isEqualTo(403);
    assertThat(status(method, path, null)).isEqualTo(401);
  }

  @Test
  void peopleSeeTheirOwnAccountOnlyWhenSignedIn() {
    assertThat(status("GET", "/users/me", null)).isEqualTo(401);
    assertThat(status("GET", "/users/me", "orders:place")).isEqualTo(404);
    assertThat(status("POST", "/users/me/password", null)).isEqualTo(401);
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

  @Test
  void showsOnlyThePublicKey() {
    var key = body(mvc.get().uri("/.well-known/jwks.json").exchange()).get("keys").get(0);

    assertThat(key.propertyNames()).containsExactlyInAnyOrder("kty", "e", "n", "kid");
    assertThat(key.get("kid").asString()).isEqualTo(TestTokens.KEY.getKeyID());
  }

  private List<String> permissions(MvcTestResult signedIn) throws Exception {
    return SignedJWT.parse(body(signedIn).get("accessToken").asString())
        .getJWTClaimsSet()
        .getStringListClaim("permissions");
  }

  private int status(String method, String path, String permission) {
    var id = UUID.randomUUID();
    var request =
        mvc.method(HttpMethod.valueOf(method))
            .uri("/api/v1" + path.replace("{id}", id.toString()))
            .contentType(MediaType.APPLICATION_JSON)
            .content(
                "{\"email\": \"%s\", \"roles\": [\"CUSTOMER\"], \"version\": 0}".formatted(id));
    if (permission != null) {
      String token =
          TestTokens.create(
              TestTokens.KEY,
              "atlas-commerce",
              UUID.randomUUID().toString(),
              Duration.ofMinutes(5),
              permission);
      request = request.header("Authorization", "Bearer " + token);
    }
    return request.exchange().getResponse().getStatus();
  }

  private void assertSameShape(MvcTestResult result, JsonNode contract) {
    assertThat(result).hasStatusOk();
    assertThat(Contracts.shape(body(result))).isEqualTo(Contracts.shape(contract.get("answer")));
  }

  private static String tokenWith(String... permissions) {
    return TestTokens.create(
        TestTokens.KEY, "atlas-commerce", "test", Duration.ofMinutes(5), permissions);
  }

  private MvcTestResult signIn(String body) {
    return mvc.post()
        .uri(Contracts.http("service-token").get("path").asString())
        .contentType(MediaType.APPLICATION_JSON)
        .content(body)
        .exchange();
  }

  private MvcTestResult get(JsonNode contract, UUID id, String token) {
    return mvc.get()
        .uri(contract.get("path").asString(), id)
        .header("Authorization", "Bearer " + token)
        .exchange();
  }

  private JsonNode body(MvcTestResult result) {
    return json.readTree(result.getResponse().getContentAsByteArray());
  }
}
