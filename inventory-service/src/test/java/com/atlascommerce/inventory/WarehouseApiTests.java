package com.atlascommerce.inventory;

import static org.assertj.core.api.Assertions.assertThat;

import com.atlascommerce.InventoryServiceTestConfiguration;
import com.jayway.jsonpath.JsonPath;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

@WithMockUser(authorities = {"stock:read", "stock:manage"})
@SpringBootTest
@AutoConfigureMockMvc
@Import(InventoryServiceTestConfiguration.class)
class WarehouseApiTests {

  @Autowired private MockMvcTester mvc;

  @Test
  void createsAndReturnsAWarehouse() {
    String code = uniqueCode();
    var created = create(code);

    assertThat(created).hasStatus(HttpStatus.CREATED);
    var loaded = mvc.get().uri(created.getResponse().getHeader("Location")).exchange();
    assertThat(loaded).hasStatusOk().bodyJson().extractingPath("$.code").isEqualTo(code);
    assertThat(loaded).bodyJson().extractingPath("$.active").isEqualTo(true);
  }

  @Test
  void rejectsADuplicateOrInvalidCode() {
    String code = uniqueCode();
    create(code);

    assertThat(create(code)).hasStatus(HttpStatus.CONFLICT);
    assertThat(create("lower case")).hasStatus(HttpStatus.BAD_REQUEST);
  }

  @Test
  void rejectsARenameBasedOnOldData() throws Exception {
    String id = JsonPath.read(create(uniqueCode()).getResponse().getContentAsString(), "$.id");
    String uri = "/api/v1/warehouses/" + id;
    String rename = "{\"name\": \"New name\", \"version\": 0}";

    assertThat(send(HttpMethod.PUT, uri, rename))
        .hasStatusOk()
        .bodyJson()
        .extractingPath("$.name")
        .isEqualTo("New name");
    assertThat(send(HttpMethod.PUT, uri, rename)).hasStatus(HttpStatus.CONFLICT);
  }

  private MvcTestResult create(String code) {
    String body = "{\"code\": \"%s\", \"name\": \"Main warehouse\"}".formatted(code);
    return send(HttpMethod.POST, "/api/v1/warehouses", body);
  }

  private MvcTestResult send(HttpMethod method, String uri, String body) {
    return mvc.method(method)
        .uri(uri)
        .contentType(MediaType.APPLICATION_JSON)
        .content(body)
        .exchange();
  }

  private static String uniqueCode() {
    return "WH-" + UUID.randomUUID().toString().substring(0, 13).toUpperCase();
  }
}
