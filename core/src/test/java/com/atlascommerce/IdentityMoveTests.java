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

/** The core must not start while the accounts are not in the identity service yet. */
@SpringBootTest
@Import(TestcontainersConfiguration.class)
@Transactional
class IdentityMoveTests {

  @Autowired private JdbcTemplate jdbc;

  @Test
  void refusesToDeleteAccountsThatWereNotMoved() throws Exception {
    createOldTable();
    jdbc.execute("INSERT INTO identity.user_account VALUES (1)");

    assertThatExceptionOfType(DataAccessException.class)
        .isThrownBy(this::migrate)
        .withMessageContaining("scripts/move-service.sh identity");
  }

  @Test
  void removesAnEmptyTable() throws Exception {
    createOldTable();

    migrate();

    assertThat(jdbc.queryForObject("SELECT to_regnamespace('identity')::text", String.class))
        .isNull();
  }

  private void createOldTable() {
    jdbc.execute("CREATE SCHEMA identity");
    jdbc.execute("CREATE TABLE identity.user_account (id INTEGER)");
  }

  private void migrate() throws Exception {
    jdbc.execute(
        Files.readString(Path.of("src/main/resources/db/migration/V22__remove_identity.sql")));
  }
}
