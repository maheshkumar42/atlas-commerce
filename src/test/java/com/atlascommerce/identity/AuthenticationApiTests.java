package com.atlascommerce.identity;

import static org.assertj.core.api.Assertions.assertThat;

import com.atlascommerce.TestcontainersConfiguration;
import com.jayway.jsonpath.JsonPath;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import javax.crypto.SecretKey;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/** Uses real tokens from the real login endpoint. */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class AuthenticationApiTests {

  private static final String PASSWORD = "correct horse battery";

  @Autowired private MockMvcTester mvc;
  @Autowired private JdbcClient jdbc;
  @Autowired private SecretKey tokenKey;

  private final String email = "user-" + UUID.randomUUID() + "@example.com";

  @Test
  void aNewCustomerCanRegisterAndSignIn() {
    // A client must not be able to choose its own role.
    var registered =
        post(
            "/auth/register",
            """
            {"email": "%s", "password": "%s", "roles": ["SYSTEM_ADMIN"]}
            """
                .formatted(email.toUpperCase(), PASSWORD));
    assertThat(registered).hasStatus(HttpStatus.CREATED);
    assertThat(registered)
        .bodyJson()
        .extractingPath("$")
        .asMap()
        .containsOnlyKeys("id", "email", "roles", "active", "version");

    var me = get("/users/me", read(login(), "$.accessToken"));

    assertThat(me).hasStatusOk().bodyJson().extractingPath("$.email").isEqualTo(email);
    assertThat(me).bodyJson().extractingPath("$.roles").asArray().containsExactly("CUSTOMER");
  }

  @Test
  void passwordsAndRefreshTokensAreNotStoredAsText() {
    register();
    String refreshToken = read(login(), "$.refreshToken");

    String hash =
        jdbc.sql("SELECT password_hash FROM identity.user_account WHERE email = ?")
            .param(email)
            .query(String.class)
            .single();
    byte[] tokenHash =
        jdbc.sql("SELECT token_hash FROM identity.login_session WHERE id = ?::uuid")
            .param(refreshToken.substring(0, 36))
            .query(byte[].class)
            .single();

    assertThat(hash).startsWith("{bcrypt}").doesNotContain(PASSWORD);
    assertThat(tokenHash).hasSize(32);
  }

  @Test
  void rejectsWeakOrTooLongPasswordsAndDuplicateEmails() {
    assertThat(register("short")).hasStatus(HttpStatus.BAD_REQUEST);
    assertThat(register("é".repeat(37))).hasStatus(HttpStatus.BAD_REQUEST);
    assertThat(register()).hasStatus(HttpStatus.CREATED);
    assertThat(register()).hasStatus(HttpStatus.CONFLICT);
  }

  @Test
  void aFailedLoginDoesNotRevealWhetherTheAccountExists() {
    var unknown = login(email, PASSWORD);
    register();
    var wrongPassword = login(email, "wrong password 123");

    assertThat(unknown).hasStatus(HttpStatus.UNAUTHORIZED);
    assertThat(wrongPassword).hasStatus(HttpStatus.UNAUTHORIZED);
    assertThat(read(unknown, "$.detail")).isEqualTo(read(wrongPassword, "$.detail"));
  }

  @Test
  void anOldRefreshTokenEndsTheLogin() {
    register();
    String first = read(login(), "$.refreshToken");
    var refreshed = refresh(first);
    assertThat(refreshed).hasStatusOk();
    String second = read(refreshed, "$.refreshToken");

    assertThat(refresh(first)).hasStatus(HttpStatus.UNAUTHORIZED);
    assertThat(refresh(second)).hasStatus(HttpStatus.UNAUTHORIZED);
  }

  /** Several rounds, because one round could pass by luck. */
  @RepeatedTest(10)
  void aRefreshTokenWorksOnlyOnceEvenAtTheSameTime() throws Exception {
    register();
    String token = read(login(), "$.refreshToken");
    var ready = new CyclicBarrier(5);
    Callable<Integer> refresh =
        () -> {
          ready.await();
          return refresh(token).getResponse().getStatus();
        };

    try (var executor = Executors.newFixedThreadPool(5)) {
      var statuses = new ArrayList<Integer>();
      for (var result : executor.invokeAll(Collections.nCopies(5, refresh))) {
        statuses.add(result.get());
      }
      assertThat(statuses).containsExactlyInAnyOrder(200, 401, 401, 401, 401);
    }
  }

  @Test
  void logoutEndsOnlyThatLogin() {
    register();
    String phone = read(login(), "$.refreshToken");
    String laptop = read(login(), "$.refreshToken");

    assertThat(post("/auth/logout", token(phone))).hasStatus(HttpStatus.NO_CONTENT);

    assertThat(refresh(phone)).hasStatus(HttpStatus.UNAUTHORIZED);
    assertThat(refresh(laptop)).hasStatusOk();
  }

  @Test
  void anExpiredLoginCannotBeRefreshed() {
    register();
    String token = read(login(), "$.refreshToken");
    jdbc.sql(
            "UPDATE identity.login_session SET expires_at = now() - interval '1 minute' WHERE id = ?::uuid")
        .param(token.substring(0, 36))
        .update();

    assertThat(refresh(token)).hasStatus(HttpStatus.UNAUTHORIZED);
    assertThat(refresh("nonsense")).hasStatus(HttpStatus.UNAUTHORIZED);
  }

  @Test
  void rejectsForgedAndExpiredAccessTokens() {
    register();
    String valid = read(login(), "$.accessToken");
    String payload = valid.split("\\.")[1];
    // A token that claims to need no signature: {"alg":"none"}
    String unsigned = "eyJhbGciOiJub25lIn0." + payload + ".";
    String otherKey =
        accessToken("another-secret-another-secret-00".getBytes(), "atlas-commerce", 5);

    assertThat(get("/users/me", valid)).hasStatusOk();
    for (String token :
        List.of(
            unsigned,
            otherKey,
            accessToken(tokenKey.getEncoded(), "atlas-commerce", -5),
            accessToken(tokenKey.getEncoded(), "someone-else", 5))) {
      assertThat(get("/users/me", token))
          .hasStatus(HttpStatus.UNAUTHORIZED)
          .hasHeader("WWW-Authenticate", "Bearer")
          .hasContentType(MediaType.APPLICATION_PROBLEM_JSON);
    }
  }

  @Test
  void anAdministratorCanChangeRolesAndDeactivateUsers() {
    String id = read(register(), "$.id");
    String customerRefreshToken = read(login(), "$.refreshToken");
    String admin = read(login("admin@example.com", "test-only-password"), "$.accessToken");
    String roles = "{\"roles\": [\"INVENTORY_MANAGER\"], \"version\": 0}";

    assertThat(send(HttpMethod.PUT, "/users/" + id + "/roles", roles, admin)).hasStatusOk();
    String manager = read(login(), "$.accessToken");
    assertThat(get("/warehouses", manager)).hasStatusOk();
    assertThat(get("/users/" + id, manager)).hasStatus(HttpStatus.FORBIDDEN);

    assertThat(send(HttpMethod.POST, "/users/" + id + "/deactivate", "", admin)).hasStatusOk();
    assertThat(login()).hasStatus(HttpStatus.UNAUTHORIZED);
    assertThat(refresh(customerRefreshToken)).hasStatus(HttpStatus.UNAUTHORIZED);
  }

  @Test
  void anAdministratorCannotLockThemselvesOut() {
    String admin = read(login("admin@example.com", "test-only-password"), "$.accessToken");
    String id = read(get("/users/me", admin), "$.id");
    String roles = "{\"roles\": [\"CUSTOMER\"], \"version\": 0}";

    assertThat(send(HttpMethod.POST, "/users/" + id + "/deactivate", "", admin))
        .hasStatus(HttpStatus.CONFLICT);
    assertThat(send(HttpMethod.PUT, "/users/" + id + "/roles", roles, admin))
        .hasStatus(HttpStatus.CONFLICT);
  }

  private static String accessToken(byte[] key, String issuer, int minutesLeft) {
    var secret = new javax.crypto.spec.SecretKeySpec(key, "HmacSHA256");
    Instant expiry = Instant.now().plus(Duration.ofMinutes(minutesLeft));
    var claims =
        JwtClaimsSet.builder()
            .issuer(issuer)
            .subject(UUID.randomUUID().toString())
            .issuedAt(expiry.minus(Duration.ofMinutes(10)))
            .expiresAt(expiry)
            .claim("permissions", List.of("users:manage"))
            .build();
    var header = JwsHeader.with(MacAlgorithm.HS256).build();
    return NimbusJwtEncoder.withSecretKey(secret)
        .build()
        .encode(JwtEncoderParameters.from(header, claims))
        .getTokenValue();
  }

  private MvcTestResult register() {
    return register(PASSWORD);
  }

  private MvcTestResult register(String password) {
    return post("/auth/register", credentials(email, password));
  }

  private MvcTestResult login() {
    return login(email, PASSWORD);
  }

  private MvcTestResult login(String email, String password) {
    return post("/auth/login", credentials(email, password));
  }

  private MvcTestResult refresh(String refreshToken) {
    return post("/auth/refresh", token(refreshToken));
  }

  private static String credentials(String email, String password) {
    return "{\"email\": \"%s\", \"password\": \"%s\"}".formatted(email, password);
  }

  private static String token(String refreshToken) {
    return "{\"refreshToken\": \"%s\"}".formatted(refreshToken);
  }

  private MvcTestResult get(String path, String accessToken) {
    return send(HttpMethod.GET, path, "", accessToken);
  }

  private MvcTestResult post(String path, String body) {
    return mvc.post()
        .uri("/api/v1" + path)
        .contentType(MediaType.APPLICATION_JSON)
        .content(body)
        .exchange();
  }

  private MvcTestResult send(HttpMethod method, String path, String body, String accessToken) {
    return mvc.method(method)
        .uri("/api/v1" + path)
        .header("Authorization", "Bearer " + accessToken)
        .contentType(MediaType.APPLICATION_JSON)
        .content(body)
        .exchange();
  }

  private static String read(MvcTestResult result, String path) {
    try {
      return JsonPath.read(result.getResponse().getContentAsString(), path);
    } catch (java.io.UnsupportedEncodingException e) {
      throw new IllegalStateException(e);
    }
  }
}
