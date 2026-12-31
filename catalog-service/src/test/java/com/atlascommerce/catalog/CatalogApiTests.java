package com.atlascommerce.catalog;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

import com.atlascommerce.CatalogServiceTestConfiguration;
import com.jayway.jsonpath.JsonPath;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

@WithMockUser(authorities = "catalog:manage")
@SpringBootTest
@AutoConfigureMockMvc
@Import(CatalogServiceTestConfiguration.class)
class CatalogApiTests {

  @Autowired private MockMvcTester mvc;
  @Autowired private JdbcClient jdbc;

  @Test
  void createsAndReturnsAProduct() {
    String sku = uniqueSku();
    MvcTestResult created = createProduct(sku, "19.99", createCategory());

    assertThat(created).hasStatus(HttpStatus.CREATED);
    var loaded = mvc.get().uri(created.getResponse().getHeader("Location")).exchange();
    assertThat(loaded).hasStatusOk();
    assertThat(loaded).bodyJson().extractingPath("$.sku").isEqualTo(sku);
    assertThat(loaded).bodyJson().extractingPath("$.price.amount").isEqualTo(19.99);
    assertThat(loaded)
        .bodyJson()
        .extractingPath("$.price")
        .asMap()
        .containsOnlyKeys("amount", "currency");
    assertThat(loaded).bodyJson().extractingPath("$.active").isEqualTo(true);
    assertThat(loaded).bodyJson().extractingPath("$.createdAt").isNotNull();
  }

  @Test
  void rejectsADuplicateSku() {
    String sku = uniqueSku();
    String categoryId = createCategory();
    createProduct(sku, "10.00", categoryId);

    assertThat(createProduct(sku, "12.00", categoryId)).hasStatus(HttpStatus.CONFLICT);
  }

  @Test
  void rejectsACategoryNameThatDiffersOnlyByCase() {
    String name = "Name " + UUID.randomUUID();
    post("/api/v1/categories", "{\"name\": \"%s\"}".formatted(name));

    assertThat(post("/api/v1/categories", "{\"name\": \"%s\"}".formatted(name.toUpperCase())))
        .hasStatus(HttpStatus.CONFLICT);
  }

  @Test
  void renamesACategory() {
    String uri = "/api/v1/categories/" + createCategory();
    String name = "Name " + UUID.randomUUID();
    String rename = "{\"name\": \"%s\", \"version\": 0}".formatted(name);

    assertThat(put(uri, rename)).hasStatusOk();
    assertThat(read(mvc.get().uri(uri).exchange(), "$.name")).isEqualTo(name);
    assertThat(put(uri, rename)).as("based on old data").hasStatus(HttpStatus.CONFLICT);
    assertThat(put("/api/v1/categories/" + createCategory(), rename))
        .as("the name of another category")
        .hasStatus(HttpStatus.CONFLICT);
  }

  @Test
  void rejectsInvalidPrices() {
    String categoryId = createCategory();

    assertThat(createProduct(uniqueSku(), "0", categoryId)).hasStatus(HttpStatus.BAD_REQUEST);
    assertThat(createProduct(uniqueSku(), "1.999", categoryId)).hasStatus(HttpStatus.BAD_REQUEST);
  }

  @Test
  void rejectsAnUnknownCategory() {
    assertThat(createProduct(uniqueSku(), "10.00", UUID.randomUUID().toString()))
        .hasStatus(HttpStatus.NOT_FOUND);
  }

  @Test
  void rejectsAnUpdateBasedOnOldData() {
    String categoryId = createCategory();
    String id = read(createProduct(uniqueSku(), "10.00", categoryId), "$.id");
    String update =
        """
        {"name": "New name", "description": "", "categoryId": "%s", "version": 0}
        """
            .formatted(categoryId);

    var first = put("/api/v1/products/" + id, update);
    var second = put("/api/v1/products/" + id, update);

    assertThat(first).hasStatusOk().bodyJson().extractingPath("$.version").isEqualTo(1);
    assertThat(second).hasStatus(HttpStatus.CONFLICT);
  }

  @Test
  void deactivatesAProductWithoutDeletingIt() {
    String id = read(createProduct(uniqueSku(), "10.00", createCategory()), "$.id");

    post("/api/v1/products/" + id + "/deactivate", "");

    assertThat(mvc.get().uri("/api/v1/products/" + id))
        .hasStatusOk()
        .bodyJson()
        .extractingPath("$.active")
        .isEqualTo(false);
  }

  @Test
  void databaseRejectsAnInvalidPriceEvenIfTheApplicationIsBypassed() {
    String id = read(createProduct(uniqueSku(), "10.00", createCategory()), "$.id");

    assertThatExceptionOfType(DataIntegrityViolationException.class)
        .isThrownBy(() ->
            jdbc.sql("UPDATE catalog.product SET price_amount = -1 WHERE id = ?::uuid")
                .param(id)
                .update());
  }

  private String createCategory() {
    String body = "{\"name\": \"Category %s\"}".formatted(UUID.randomUUID());
    return read(post("/api/v1/categories", body), "$.id");
  }

  private MvcTestResult createProduct(String sku, String price, String categoryId) {
    return post(
        "/api/v1/products",
        """
        {"sku": "%s", "name": "Product", "description": "Text", "price": %s, "categoryId": "%s"}
        """
            .formatted(sku, price, categoryId));
  }

  private MvcTestResult post(String uri, String body) {
    return mvc.post().uri(uri).contentType(MediaType.APPLICATION_JSON).content(body).exchange();
  }

  private MvcTestResult put(String uri, String body) {
    return mvc.put().uri(uri).contentType(MediaType.APPLICATION_JSON).content(body).exchange();
  }

  private static String read(MvcTestResult result, String path) {
    try {
      return JsonPath.read(result.getResponse().getContentAsString(), path);
    } catch (java.io.UnsupportedEncodingException e) {
      throw new IllegalStateException(e);
    }
  }

  private static String uniqueSku() {
    return "SKU-" + UUID.randomUUID().toString().substring(0, 13).toUpperCase();
  }
}
