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

/** The core must not start while its payments are not in the payment service yet. */
@SpringBootTest
@Import(TestcontainersConfiguration.class)
@Transactional
class PaymentsMoveTests {

  @Autowired private JdbcTemplate jdbc;

  @Test
  void refusesToDeletePaymentsThatWereNotMoved() throws Exception {
    createOldTables();
    jdbc.execute("INSERT INTO payments.payment VALUES (1)");

    assertThatExceptionOfType(DataAccessException.class)
        .isThrownBy(this::migrate)
        .withMessageContaining("scripts/move-payments.sh");
  }

  @Test
  void removesEmptyTables() throws Exception {
    createOldTables();

    migrate();

    assertThat(jdbc.queryForObject("SELECT to_regnamespace('payments')::text", String.class))
        .isNull();
  }

  private void createOldTables() {
    jdbc.execute("CREATE SCHEMA payments");
    jdbc.execute("CREATE TABLE payments.payment (id INTEGER)");
    jdbc.execute("CREATE TABLE payments.reconciliation (id INTEGER)");
  }

  private void migrate() throws Exception {
    jdbc.execute(
        Files.readString(Path.of("src/main/resources/db/migration/V18__remove_payments.sql")));
  }
}
