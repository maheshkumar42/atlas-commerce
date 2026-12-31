package com.atlascommerce;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

/** The core must not start while its products are not in the catalog service yet. */
@SpringBootTest
@Import(TestcontainersConfiguration.class)
@Transactional
class CatalogMoveTests {

  @Autowired private JdbcTemplate jdbc;

  @Test
  void refusesToDeleteProductsThatWereNotMoved() throws Exception {
    createOldTable();
    jdbc.execute("INSERT INTO catalog.category VALUES (1)");

    assertThatExceptionOfType(DataAccessException.class)
        .isThrownBy(this::migrate)
        .withMessageContaining("scripts/move-service.sh catalog");
  }

  @Test
  void removesAnEmptyTable() throws Exception {
    createOldTable();

    migrate();

    assertThat(jdbc.queryForObject("SELECT to_regnamespace('catalog')::text", String.class))
        .isNull();
  }

  private void createOldTable() {
    jdbc.execute("CREATE SCHEMA catalog");
    jdbc.execute("CREATE TABLE catalog.category (id INTEGER)");
  }

  private void migrate() throws Exception {
    jdbc.execute(
        Files.readString(Path.of("src/main/resources/db/migration/V20__remove_catalog.sql")));
  }
}
