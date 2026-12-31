package com.atlascommerce.gateway;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

/** Nothing listens on port 1. */
@SpringBootTest(
    properties = {
      "atlas.gateway.core-url=http://localhost:1",
      "atlas.gateway.notification-service-url=http://localhost:1",
      "atlas.gateway.payment-service-url=http://localhost:1",
      "atlas.gateway.fulfillment-service-url=http://localhost:1",
      "atlas.gateway.catalog-service-url=http://localhost:1",
      "atlas.gateway.inventory-service-url=http://localhost:1",
      "atlas.gateway.identity-service-url=http://localhost:1",
      "spring.data.redis.port=1"
    })
@AutoConfigureMockMvc
class ServiceDownTests {

  @Autowired private MockMvcTester mvc;

  @Test
  void asksTheClientToTryAgainAndStaysHealthyItself() {
    var answer = mvc.get().uri("/api/v1/orders").exchange();

    assertThat(answer).hasStatus(503).hasContentType(MediaType.APPLICATION_PROBLEM_JSON);
    assertThat(answer.getResponse().getHeader("Retry-After")).isEqualTo("10");
    assertThat(answer).bodyText().contains("correlationId").doesNotContain("localhost");
    assertThat(mvc.get().uri("/actuator/health/readiness")).hasStatusOk();
  }
}
