package com.atlascommerce.gateway;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

@SpringBootTest(
    properties = {
      "atlas.protection.enabled=true",
      "spring.http.clients.read-timeout=200ms",
      "spring.data.redis.port=1"
    })
@AutoConfigureMockMvc
class ProtectionTests {

  private static final FakeService SERVICE = new FakeService("service");

  @DynamicPropertySource
  static void services(DynamicPropertyRegistry properties) {
    for (String name :
        new String[] {
          "core",
          "notification-service",
          "payment-service",
          "fulfillment-service",
          "catalog-service",
          "inventory-service",
          "identity-service"
        }) {
      properties.add("atlas.gateway." + name + "-url", SERVICE::url);
    }
  }

  @Autowired private MockMvcTester mvc;
  @Autowired private Protections protections;

  @Test
  void aFrozenServiceDoesNotStopTheOthers() {
    for (int i = 0; i < 10; i++) {
      assertThat(mvc.get().uri("/api/v1/warehouses/slow")).hasStatus(504);
    }
    int calls = SERVICE.count();

    var answer = mvc.get().uri("/api/v1/warehouses").exchange();

    assertThat(answer).hasStatus(503);
    assertThat(answer.getResponse().getHeader("Retry-After")).isEqualTo("10");
    assertThat(SERVICE.count()).isEqualTo(calls);
    assertThat(mvc.get().uri("/api/v1/products")).hasStatusOk();
  }

  @Test
  void doesNotAskRedisForEveryRequestWhileItIsDown() {
    for (int i = 0; i < 10; i++) {
      assertThat(mvc.get().uri("/api/v1/orders")).hasStatusOk();
    }
    var redis = protections.breaker("redis");
    long failed = redis.getMetrics().getNumberOfFailedCalls();

    assertThat(mvc.get().uri("/api/v1/orders")).hasStatusOk();

    assertThat(redis.getMetrics().getNumberOfNotPermittedCalls()).isPositive();
    assertThat(redis.getMetrics().getNumberOfFailedCalls()).isEqualTo(failed);
  }
}
