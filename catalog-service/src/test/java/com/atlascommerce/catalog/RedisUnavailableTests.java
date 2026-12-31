package com.atlascommerce.catalog;

import static org.assertj.core.api.Assertions.assertThat;

import com.atlascommerce.CatalogServiceTestConfiguration;
import com.atlascommerce.platform.Measured;
import com.jayway.jsonpath.JsonPath;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Tags;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.testcontainers.containers.GenericContainer;

/** Uses its own application and containers, because it stops Redis. */
@WithMockUser(authorities = "catalog:manage")
@SpringBootTest(
    properties = {"spring.application.name=atlas-without-redis", "atlas.protection.enabled=true"})
@AutoConfigureMockMvc
@DirtiesContext
@Import(CatalogServiceTestConfiguration.class)
class RedisUnavailableTests {

  @Autowired private MockMvcTester mvc;
  @Autowired private List<Measured> measured;
  @Autowired private MeterRegistry metrics;
  @Autowired private GenericContainer<?> redisContainer;

  @Test
  void productsCanStillBeReadAndChanged() throws Exception {
    String category = "{\"name\": \"Category %s\"}".formatted(UUID.randomUUID());
    String categoryId = read(send(HttpMethod.POST, "/api/v1/categories", category), "$.id");
    String product =
        """
        {"sku": "SKU-1", "name": "Product", "description": "", "price": 10.00, "categoryId": "%s"}
        """
            .formatted(categoryId);
    String uri =
        "/api/v1/products/" + read(send(HttpMethod.POST, "/api/v1/products", product), "$.id");
    assertThat(mvc.get().uri(uri)).hasStatusOk();

    assertThat(measuredRedis()).containsExactly(1);

    redisContainer.stop();

    assertThat(mvc.get().uri(uri)).hasStatusOk();
    assertThat(send(HttpMethod.PUT, uri + "/price", "{\"price\": 12.00, \"version\": 0}"))
        .hasStatusOk();
    assertThat(mvc.get().uri(uri)).bodyJson().extractingPath("$.price.amount").isEqualTo(12.0);
    assertThat(mvc.get().uri("/actuator/health/readiness")).hasStatusOk();
    assertThat(mvc.get().uri("/actuator/health"))
        .hasStatus(503)
        .bodyJson()
        .extractingPath("$.components.redis.status")
        .isEqualTo("DOWN");
    assertThat(measuredRedis()).containsExactly(0);

    for (int i = 0; i < 10; i++) {
      assertThat(mvc.get().uri(uri)).hasStatusOk();
    }
    assertThat(
            metrics
                .get("resilience4j.circuitbreaker.state")
                .tags("name", "redis", "state", "open")
                .gauge()
                .value())
        .as("we stopped asking Redis")
        .isEqualTo(1);
  }

  /** What operators see in Grafana. */
  private List<Number> measuredRedis() {
    return measured.stream()
        .flatMap(source -> source.measurements().stream())
        .filter(found -> found.tags().equals(Tags.of("dependency", "redis")))
        .<Number>map(found -> found.source().get())
        .toList();
  }

  private MvcTestResult send(HttpMethod method, String uri, String body) {
    return mvc.method(method)
        .uri(uri)
        .contentType(MediaType.APPLICATION_JSON)
        .content(body)
        .exchange();
  }

  private static String read(MvcTestResult result, String path) throws Exception {
    return JsonPath.read(result.getResponse().getContentAsString(), path);
  }
}
