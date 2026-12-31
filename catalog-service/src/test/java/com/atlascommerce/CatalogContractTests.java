package com.atlascommerce;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import com.atlascommerce.catalog.internal.application.CategoryService;
import com.atlascommerce.catalog.internal.application.ProductService;
import com.atlascommerce.catalog.internal.application.ProductView;
import com.atlascommerce.catalog.internal.domain.Sku;
import com.atlascommerce.platform.AuditLog;
import com.atlascommerce.platform.Money;
import com.nimbusds.jose.jwk.RSAKey;
import java.math.BigDecimal;
import java.time.Duration;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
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
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Protects those who call this service, and decides who may call it. */
@SpringBootTest
@AutoConfigureMockMvc
@Import(CatalogServiceTestConfiguration.class)
class CatalogContractTests {

  private static final JsonNode PRODUCTS = Contracts.http("products");
  private static final String READ = PRODUCTS.get("permission").asString();
  private static final UUID PERSON = new UUID(0, 4);

  @Autowired private MockMvcTester mvc;
  @Autowired private JsonMapper json;
  @Autowired private JdbcClient jdbc;
  @Autowired private ProductService products;
  @Autowired private CategoryService categories;
  @Autowired private AuditLog audit;

  @Autowired
  @Qualifier("requestMappingHandlerMapping")
  private RequestMappingHandlerMapping endpoints;

  @Test
  void answersAsPromised() {
    var sold = createProduct("20.00");
    var gone = createProduct("5.50");
    products.deactivate(gone.id());

    var answer = body(find(sold.sku() + "&sku=" + gone.sku() + "&sku=UNKNOWN"));

    assertThat(Contracts.shape(answer)).isEqualTo(Contracts.shape(PRODUCTS.get("answer")));
    assertThat(answer.get("products").valueStream())
        .extracting(
            product -> product.get("sku").asString(),
            product -> product.get("name").asString(),
            product -> product.at("/price/amount").asDouble(),
            product -> product.get("active").asBoolean())
        .containsExactlyInAnyOrder(
            tuple(sold.sku(), "Shirt", 20.0, true), tuple(gone.sku(), "Shirt", 5.5, false));
  }

  /** Customers pay these prices, so a copy that is a few minutes old is not good enough. */
  @Test
  void neverAnswersOtherServicesFromTheCache() {
    var product = createProduct("60.00");
    products.get(product.id());
    find(product.sku());

    jdbc.sql("UPDATE catalog.product SET price_amount = 70 WHERE id = ?")
        .param(product.id())
        .update();

    assertThat(body(find(product.sku())).at("/products/0/price/amount").decimalValue())
        .isEqualByComparingTo("70");
  }

  @Test
  void answersForTheLargestCart() {
    String skus =
        IntStream.range(0, 50)
            .mapToObj(i -> "SKU-" + "X".repeat(33) + (100 + i))
            .collect(Collectors.joining("&sku="));

    assertThat(find(skus)).hasStatusOk();
    assertThat(
            find(IntStream.range(0, 101).mapToObj(i -> "S" + i).collect(Collectors.joining(","))))
        .hasStatus(400);
  }

  @Test
  void onlyServicesMayAsk() {
    assertThat(find("SKU-1", TestTokens.KEY, "catalog:manage")).hasStatus(403);
    assertThat(find("SKU-1", TestTokens.newKey(), READ)).hasStatus(401);
    assertThat(mvc.get().uri("/internal/v1/products?sku=SKU-1")).hasStatus(401);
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
  @ValueSource(strings = {"/products", "/products/{id}", "/categories", "/categories/{id}"})
  void everyoneMayLookAround(String path) {
    assertThat(
            mvc.get()
                .uri("/api/v1" + path.replace("{id}", UUID.randomUUID().toString()))
                .exchange()
                .getResponse()
                .getStatus())
        .isIn(200, 404);
  }

  @ParameterizedTest
  @CsvSource({
    "GET,  /products/{id}/price-history,    catalog:manage",
    "POST, /products,                       catalog:manage",
    "PUT,  /products/{id},                  catalog:manage",
    "PUT,  /products/{id}/price,            catalog:manage",
    "POST, /products/{id}/activate,         catalog:manage",
    "POST, /products/{id}/deactivate,       catalog:manage",
    "POST, /categories,                     catalog:manage",
    "PUT,  /categories/{id},                catalog:manage",
    "GET,  /services/catalog/events/status, events:manage",
    "GET,  /services/catalog/audit-entries, audit:read",
  })
  void peopleNeedTheRightPermission(String method, String path, String permission) {
    assertThat(status(method, path, permission)).isIn(200, 201, 404);
    assertThat(status(method, path, READ)).isEqualTo(403);
    assertThat(status(method, path, "orders:place")).isEqualTo(403);
    assertThat(
            mvc.method(HttpMethod.valueOf(method))
                .uri("/api/v1" + path.replace("{id}", UUID.randomUUID().toString())))
        .hasStatus(401);
  }

  @Test
  void showsWhoChangedAPrice() {
    var product = createProduct("10.00");
    assertThat(
            exchange(
                HttpMethod.PUT,
                "/api/v1/products/" + product.id() + "/price",
                "{\"price\": 12.50, \"version\": 0}",
                TestTokens.KEY,
                "catalog:manage"))
        .hasStatusOk();

    var newest = audit.find(null, product.id().toString(), Long.MAX_VALUE).getFirst();

    assertThat(newest.actor()).isEqualTo(PERSON.toString());
    assertThat(newest.details()).isEqualTo("From 10.00 to 12.50");
    assertThat(audit.find(null, product.id().toString(), newest.id()))
        .extracting("action")
        .containsExactly("product.created");
  }

  private ProductView createProduct(String price) {
    String unique = UUID.randomUUID().toString().substring(0, 13).toUpperCase();
    var category = categories.create("Category " + unique);
    return products.create(
        new Sku("SKU-" + unique), "Shirt", "", Money.usd(new BigDecimal(price)), category.id());
  }

  private int status(String method, String path, String permission) {
    String id = UUID.randomUUID().toString();
    return exchange(
            HttpMethod.valueOf(method),
            "/api/v1" + path.replace("{id}", id),
            """
            {"sku": "SKU-1", "name": "%1$s", "description": "", "price": 1, "categoryId": "%1$s",
             "version": 0}
            """
                .formatted(id),
            TestTokens.KEY,
            permission)
        .getResponse()
        .getStatus();
  }

  private MvcTestResult find(String skus) {
    return find(skus, TestTokens.KEY, READ);
  }

  private MvcTestResult find(String skus, RSAKey key, String permission) {
    return exchange(
        HttpMethod.valueOf(PRODUCTS.get("method").asString()),
        PRODUCTS.get("path").asString().replace("{sku}", skus),
        "",
        key,
        permission);
  }

  private JsonNode body(MvcTestResult result) {
    assertThat(result).hasStatusOk();
    return json.readTree(result.getResponse().getContentAsByteArray());
  }

  private MvcTestResult exchange(
      HttpMethod method, String path, String body, RSAKey key, String permission) {
    String token =
        TestTokens.create(
            key, "atlas-commerce", PERSON.toString(), Duration.ofMinutes(5), permission);
    return mvc.method(method)
        .uri(path)
        .header("Authorization", "Bearer " + token)
        .contentType(MediaType.APPLICATION_JSON)
        .content(body)
        .exchange();
  }
}
