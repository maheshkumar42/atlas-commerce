package com.atlascommerce;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class AtlasCommerceApplicationTests {

  @Autowired private MockMvcTester mvc;

  @Autowired private JdbcClient jdbc;

  @Test
  void healthEndpointReportsUp() {
    assertThat(mvc.get().uri("/actuator/health"))
        .hasStatusOk()
        .bodyJson()
        .extractingPath("$.status")
        .isEqualTo("UP");
  }

  @Test
  void migrationsCreateOneSchemaPerModule() {
    var schemas =
        jdbc.sql("SELECT schema_name FROM information_schema.schemata").query(String.class).list();

    assertThat(schemas)
        .contains(
            "identity",
            "catalog",
            "inventory",
            "cart",
            "orders",
            "payments",
            "fulfillment",
            "notifications",
            "reporting");
  }
}
