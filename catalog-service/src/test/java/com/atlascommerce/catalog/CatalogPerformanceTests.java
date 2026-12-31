package com.atlascommerce.catalog;

import static org.assertj.core.api.Assertions.assertThat;

import com.atlascommerce.CatalogServiceTestConfiguration;
import com.jayway.jsonpath.JsonPath;
import jakarta.persistence.EntityManagerFactory;
import java.util.UUID;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/** Counts database queries, because a slow query pattern still returns correct results. */
@WithMockUser(authorities = "catalog:manage")
@SpringBootTest
@AutoConfigureMockMvc
@Import(CatalogServiceTestConfiguration.class)
class CatalogPerformanceTests {

  @Autowired private MockMvcTester mvc;
  @Autowired private EntityManagerFactory entityManagerFactory;

  private Statistics statistics;

  @BeforeEach
  void countQueries() {
    statistics = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
    statistics.setStatisticsEnabled(true);
  }

  @AfterEach
  void stopCounting() {
    statistics.setStatisticsEnabled(false);
  }

  @Test
  void searchLoadsProductsAndCategoriesInOneQuery() throws Exception {
    String word = "Word" + UUID.randomUUID().toString().substring(0, 8);
    for (int i = 0; i < 5; i++) {
      createProduct(word + " " + i);
    }
    statistics.clear();

    var result = mvc.get().uri("/api/v1/products?q=" + word).exchange();

    assertThat(result).bodyJson().extractingPath("$.items.length()").isEqualTo(5);
    assertThat(result)
        .bodyJson()
        .extractingPath("$.items[0].categoryName")
        .asString()
        .startsWith("Category");
    assertThat(statistics.getPrepareStatementCount()).isEqualTo(1);
  }

  @Test
  void readsAProductFromTheCacheTheSecondTime() throws Exception {
    String uri = "/api/v1/products/" + createProduct("Product");
    var first = mvc.get().uri(uri).exchange();
    statistics.clear();

    var second = mvc.get().uri(uri).exchange();

    assertThat(statistics.getPrepareStatementCount()).isZero();
    assertThat(second.getResponse().getContentAsString())
        .isEqualTo(first.getResponse().getContentAsString());
  }

  @Test
  void everyChangeIsVisibleImmediately() throws Exception {
    String uri = "/api/v1/products/" + createProduct("Old name");
    String categoryId = read(mvc.get().uri(uri).exchange(), "$.categoryId");

    send(HttpMethod.PUT, uri + "/price", "{\"price\": 25.00, \"version\": 0}");
    assertThat(mvc.get().uri(uri)).bodyJson().extractingPath("$.price.amount").isEqualTo(25.0);

    String details =
        "{\"name\": \"New name\", \"description\": \"\", \"categoryId\": \"%s\", \"version\": 1}";
    send(HttpMethod.PUT, uri, details.formatted(categoryId));
    assertThat(mvc.get().uri(uri)).bodyJson().extractingPath("$.name").isEqualTo("New name");

    send(HttpMethod.POST, uri + "/deactivate", "");
    assertThat(mvc.get().uri(uri)).bodyJson().extractingPath("$.active").isEqualTo(false);

    send(HttpMethod.POST, uri + "/activate", "");
    assertThat(mvc.get().uri(uri)).bodyJson().extractingPath("$.active").isEqualTo(true);
  }

  private String createProduct(String name) throws Exception {
    String category = "{\"name\": \"Category %s\"}".formatted(UUID.randomUUID());
    String categoryId = read(send(HttpMethod.POST, "/api/v1/categories", category), "$.id");
    String sku = "SKU-" + UUID.randomUUID().toString().substring(0, 13).toUpperCase();
    String product =
        """
        {"sku": "%s", "name": "%s", "description": "", "price": 10.00, "categoryId": "%s"}
        """
            .formatted(sku, name, categoryId);
    return read(send(HttpMethod.POST, "/api/v1/products", product), "$.id");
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
