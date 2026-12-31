package com.atlascommerce.catalog;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;

import com.atlascommerce.CatalogServiceTestConfiguration;
import com.jayway.jsonpath.JsonPath;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

@WithMockUser(authorities = "catalog:manage")
@SpringBootTest
@AutoConfigureMockMvc
@Import(CatalogServiceTestConfiguration.class)
class ProductSearchAndPricingTests {

  @Autowired private MockMvcTester mvc;

  /** Every test searches only its own category, so tests cannot affect each other. */
  private String categoryId;

  @BeforeEach
  void createCategory() throws Exception {
    String body = "{\"name\": \"Category %s\"}".formatted(UUID.randomUUID());
    categoryId = read(send("POST", "/api/v1/categories", body), "$.id");
  }

  @Test
  void findsProductsByNameIgnoringCase() throws Exception {
    createProduct("Java in Practice", "30.00");
    createProduct("Cooking Basics", "20.00");

    assertThat(names("&q=JAVA")).containsExactly("Java in Practice");
  }

  @Test
  void treatsWildcardsAsNormalText() throws Exception {
    createProduct("100% Cotton Shirt", "15.00");
    createProduct("Wool Shirt", "25.00");

    assertThat(names("&q=%25")).containsExactly("100% Cotton Shirt");
    assertThat(names("&q=_")).isEmpty();
  }

  @Test
  void filtersByPriceIncludingTheLimits() throws Exception {
    createProduct("A", "10.00");
    createProduct("B", "20.00");
    createProduct("C", "30.00");
    createProduct("D", "30.01");

    assertThat(names("&minPrice=20&maxPrice=30&sort=PRICE_ASC")).containsExactly("B", "C");
  }

  @Test
  void sortsResults() throws Exception {
    createProduct("B", "10.00");
    createProduct("A", "30.00");
    createProduct("C", "20.00");

    assertThat(names("&sort=NAME")).containsExactly("A", "B", "C");
    assertThat(names("&sort=PRICE_DESC")).containsExactly("A", "C", "B");
    assertThat(names("")).containsExactly("C", "A", "B");
  }

  @Test
  void hidesInactiveProducts() throws Exception {
    String id = createProduct("Hidden", "10.00");
    send("POST", "/api/v1/products/" + id + "/deactivate", "");

    assertThat(names("")).isEmpty();
  }

  @Test
  void pagesContainEveryProductOnceEvenWhenPricesAreEqual() throws Exception {
    for (int i = 0; i < 7; i++) {
      createProduct("Product " + i, "10.00");
    }

    List<String> all = new ArrayList<>();
    for (int page = 0; page < 3; page++) {
      all.addAll(names("&sort=PRICE_ASC&size=3&page=" + page));
    }

    assertThat(all).hasSize(7).doesNotHaveDuplicates();
    assertThat(search("&size=3")).bodyJson().extractingPath("$.totalItems").isEqualTo(7);
    assertThat(search("&size=3")).bodyJson().extractingPath("$.totalPages").isEqualTo(3);
  }

  @ParameterizedTest
  @ValueSource(strings = {"&size=101", "&page=-1", "&sort=password", "&minPrice=20&maxPrice=10"})
  void rejectsInvalidSearches(String parameters) {
    assertThat(search(parameters))
        .hasStatus(HttpStatus.BAD_REQUEST)
        .bodyText()
        .doesNotContain("com.atlascommerce");
  }

  @Test
  void changesThePriceAndKeepsItsHistory() throws Exception {
    String id = createProduct("Product", "10.00");

    assertThat(changePrice(id, "12.50", 0)).hasStatusOk();
    assertThat(changePrice(id, "11.00", 1)).hasStatusOk();

    var history = mvc.get().uri("/api/v1/products/" + id + "/price-history").exchange();
    List<Double> newAmounts = read(history, "$[*].newAmount");
    List<Double> oldAmounts = read(history, "$[*].oldAmount");
    assertThat(newAmounts).containsExactly(11.0, 12.5);
    assertThat(oldAmounts).containsExactly(12.5, 10.0);
  }

  @Test
  void doesNotRecordAnUnchangedPrice() throws Exception {
    String id = createProduct("Product", "10.00");

    assertThat(changePrice(id, "10.0", 0)).hasStatusOk();

    var history = mvc.get().uri("/api/v1/products/" + id + "/price-history").exchange();
    List<Object> changes = read(history, "$");
    assertThat(changes).isEmpty();
  }

  @Test
  void onlyOneOfTwoSimultaneousPriceChangesSucceeds() throws Exception {
    String id = createProduct("Product", "10.00");
    var barrier = new CyclicBarrier(2);

    List<Integer> statuses = new ArrayList<>();
    try (var executor = Executors.newFixedThreadPool(2)) {
      List<Callable<Integer>> changes =
          List.of(changeWhenReady(barrier, id, "11.00"), changeWhenReady(barrier, id, "12.00"));
      for (var result : executor.invokeAll(changes)) {
        statuses.add(result.get());
      }
    }

    assertThat(statuses).containsExactlyInAnyOrder(200, 409);
    var history = mvc.get().uri("/api/v1/products/" + id + "/price-history").exchange();
    List<Object> saved = read(history, "$");
    assertThat(saved).hasSize(1);
  }

  private Callable<Integer> changeWhenReady(CyclicBarrier barrier, String id, String price) {
    return () -> {
      barrier.await();
      return changePrice(id, price, 0).getResponse().getStatus();
    };
  }

  private String createProduct(String name, String price) throws Exception {
    String sku = "SKU-" + UUID.randomUUID().toString().substring(0, 13).toUpperCase();
    String body =
        """
        {"sku": "%s", "name": "%s", "description": "", "price": %s, "categoryId": "%s"}
        """
            .formatted(sku, name, price, categoryId);
    return read(send("POST", "/api/v1/products", body), "$.id");
  }

  private MvcTestResult changePrice(String id, String price, long version) {
    String body = "{\"price\": %s, \"version\": %d}".formatted(price, version);
    return send("PUT", "/api/v1/products/" + id + "/price", body);
  }

  private MvcTestResult search(String parameters) {
    var uri = java.net.URI.create("/api/v1/products?categoryId=" + categoryId + parameters);
    return mvc.get().uri(uri).exchange();
  }

  private List<String> names(String parameters) throws Exception {
    return read(search(parameters), "$.items[*].name");
  }

  private MvcTestResult send(String method, String uri, String body) {
    return mvc.method(org.springframework.http.HttpMethod.valueOf(method))
        .uri(uri)
        .with(user("manager").authorities(new SimpleGrantedAuthority("catalog:manage")))
        .contentType(MediaType.APPLICATION_JSON)
        .content(body)
        .exchange();
  }

  private static <T> T read(MvcTestResult result, String path) throws Exception {
    return JsonPath.read(result.getResponse().getContentAsString(), path);
  }
}
