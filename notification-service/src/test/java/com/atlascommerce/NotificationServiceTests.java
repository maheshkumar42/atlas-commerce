package com.atlascommerce;

import static org.assertj.core.api.Assertions.assertThat;

import com.nimbusds.jose.jwk.RSAKey;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.http.HttpMethod;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

/** Checks that the service works alone, and who may call it with a token from the services. */
@SpringBootTest
@AutoConfigureMockMvc
@Import(ServiceTestConfiguration.class)
class NotificationServiceTests {

  @Autowired private MockMvcTester mvc;
  @Autowired private Flyway flyway;
  @Autowired private JdbcClient jdbc;

  @Autowired
  @Qualifier("requestMappingHandlerMapping")
  private RequestMappingHandlerMapping endpoints;

  @Test
  void isHealthy() {
    assertThat(mvc.get().uri("/actuator/health")).hasStatusOk();
  }

  /** Our database user has the same name as our schema, which once confused Flyway. */
  @Test
  void canStartAgainWhenTheUserAndASchemaHaveTheSameName() {
    jdbc.sql("DO $$ BEGIN EXECUTE 'CREATE SCHEMA ' || quote_ident(current_user); END $$").update();
    jdbc.sql("DO $$ BEGIN EXECUTE 'CREATE TABLE ' || quote_ident(current_user) || '.t ()'; END $$")
        .update();

    assertThat(flyway.migrate().migrationsExecuted).isZero();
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
    "GET,  /notifications,                 orders:manage",
    "POST, /notifications/{id}/send-again, orders:manage",
    "GET, /services/notifications/events/status, events:manage",
    "GET, /services/notifications/events/dead-letters, events:manage",
    "GET, /services/notifications/audit-entries, audit:read",
  })
  void acceptsTokensOfTheIdentityService(String method, String path, String permission) {
    assertThat(status(method, path, token(TestTokens.KEY, permission))).isIn(200, 404);
    assertThat(status(method, path, token(TestTokens.KEY, "orders:place"))).isEqualTo(403);
    assertThat(status(method, path, token(TestTokens.newKey(), permission))).isEqualTo(401);
    assertThat(status(method, path, null)).isEqualTo(401);
  }

  @Test
  void rejectsExpiredTokensAndOtherIssuers() {
    for (var token :
        List.of(
            TestTokens.create(
                TestTokens.KEY, "atlas-commerce", "x", Duration.ofMinutes(-5), "orders:manage"),
            TestTokens.create(
                TestTokens.KEY, "someone-else", "x", Duration.ofMinutes(5), "orders:manage"))) {
      assertThat(status("GET", "/notifications", token)).isEqualTo(401);
    }
  }

  private static String token(RSAKey key, String permission) {
    return TestTokens.create(
        key, "atlas-commerce", UUID.randomUUID().toString(), Duration.ofMinutes(5), permission);
  }

  private int status(String method, String path, String token) {
    var request =
        mvc.method(HttpMethod.valueOf(method))
            .uri("/api/v1" + path.replace("{id}", UUID.randomUUID().toString()));
    if (token != null) {
      request = request.header("Authorization", "Bearer " + token);
    }
    return request.exchange().getResponse().getStatus();
  }
}
