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

/** The core must not delete emails that nobody has checked. */
@SpringBootTest
@Import(TestcontainersConfiguration.class)
@Transactional
class NotificationsMoveTests {

  @Autowired private JdbcTemplate jdbc;

  @Test
  void refusesToDeleteEmailsThatWereNotChecked() throws Exception {
    createOldTable();
    jdbc.execute("INSERT INTO notifications.notification VALUES (1)");

    assertThatExceptionOfType(DataAccessException.class)
        .isThrownBy(this::migrate)
        .withMessageContaining("scripts/delete-old-copies.sh");
  }

  @Test
  void removesAnEmptyTable() throws Exception {
    createOldTable();

    migrate();

    assertThat(jdbc.queryForObject("SELECT to_regnamespace('notifications')::text", String.class))
        .isNull();
  }

  private void createOldTable() {
    jdbc.execute("CREATE SCHEMA notifications");
    jdbc.execute("CREATE TABLE notifications.notification (id INTEGER)");
    jdbc.execute("CREATE TABLE notifications.order_customer (id INTEGER)");
  }

  private void migrate() throws Exception {
    jdbc.execute(
        Files.readString(Path.of("src/main/resources/db/migration/V23__remove_notifications.sql")));
  }
}
