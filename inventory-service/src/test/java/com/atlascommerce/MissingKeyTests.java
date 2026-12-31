package com.atlascommerce;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

/** A service that starts while the core is down cannot check access tokens yet. */
@SpringBootTest(properties = "atlas.security.key-url=http://localhost:1/keys")
@AutoConfigureMockMvc
@Import(SharedTestConfiguration.class)
class MissingKeyTests {

  @Autowired private MockMvcTester mvc;

  @Test
  void asksPeopleToTryAgainAndDoesNotSignThemOut() {
    String token =
        TestTokens.create(
            TestTokens.KEY, "atlas-commerce", "ana", Duration.ofMinutes(5), "stock:read");

    var answer =
        mvc.get().uri("/api/v1/warehouses").header("Authorization", "Bearer " + token).exchange();

    assertThat(answer).hasStatus(HttpStatus.SERVICE_UNAVAILABLE);
    assertThat(answer).bodyJson().extractingPath("$.detail").asString().contains("Try again soon");
    assertThat(mvc.get().uri("/api/v1/warehouses")).hasStatus(HttpStatus.UNAUTHORIZED);
  }
}
