package com.atlascommerce.gateway;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.testcontainers.containers.GenericContainer;

@SpringBootTest(
    properties = {
      "atlas.rate-limit.requests-per-minute=20",
      "atlas.rate-limit.auth-requests-per-minute=5"
    })
@AutoConfigureMockMvc
@Import(RateLimitTests.Redis.class)
class RateLimitTests {

  private static final FakeService CORE = new FakeService("core");

  @TestConfiguration(proxyBeanMethods = false)
  static class Redis {

    @Bean
    @ServiceConnection(name = "redis")
    GenericContainer<?> redisContainer() {
      return new GenericContainer<>("redis:8").withExposedPorts(6379);
    }
  }

  @DynamicPropertySource
  static void services(DynamicPropertyRegistry properties) {
    properties.add("atlas.gateway.core-url", CORE::url);
    properties.add("atlas.gateway.catalog-service-url", CORE::url);
    properties.add("atlas.gateway.inventory-service-url", CORE::url);
    properties.add("atlas.gateway.identity-service-url", CORE::url);
  }

  @Autowired private MockMvcTester mvc;
  @Autowired private StringRedisTemplate redis;

  @Test
  void slowsDownOneAddressWithoutAffectingOthers() {
    // Twice the limit and one more, so this also works when a new minute starts halfway.
    MvcTestResult last = null;
    for (int i = 0; i < 11; i++) {
      last = post("/api/v1/auth/logout", "10.0.0.1");
    }

    assertThat(last).hasStatus(429).hasContentType(MediaType.APPLICATION_PROBLEM_JSON);
    assertThat(Integer.parseInt(last.getResponse().getHeader("Retry-After"))).isBetween(1, 60);
    assertThat(last.getResponse().getHeader("X-Correlation-Id")).isNotBlank();
    assertThat(post("/api/v1/auth/logout", "10.0.0.2")).hasStatus(200);
    assertThat(get("/api/v1/categories", "10.0.0.1")).hasStatus(200);
  }

  @Test
  void countsRequestsWithInvalidTokensButNotHealthChecks() {
    for (int i = 0; i < 41; i++) {
      get("/api/v1/warehouses", "10.0.0.3");
      assertThat(get("/actuator/health", "10.0.0.3")).hasStatus(200);
    }
    assertThat(get("/api/v1/warehouses", "10.0.0.3")).hasStatus(429);
  }

  @Test
  void countersDisappearByThemselves() {
    get("/api/v1/categories", "10.0.0.4");

    assertThat(redis.keys("rate:api:10.0.0.4:*"))
        .isNotEmpty()
        .allSatisfy(key -> assertThat(redis.getExpire(key)).isBetween(1L, 60L));
  }

  private MvcTestResult get(String uri, String address) {
    return mvc.get().uri(uri).with(from(address)).exchange();
  }

  private MvcTestResult post(String uri, String address) {
    return mvc.post()
        .uri(uri)
        .with(from(address))
        .contentType(MediaType.APPLICATION_JSON)
        .content("{}")
        .exchange();
  }

  private static org.springframework.test.web.servlet.request.RequestPostProcessor from(
      String address) {
    return request -> {
      request.setRemoteAddr(address);
      return request;
    };
  }
}
