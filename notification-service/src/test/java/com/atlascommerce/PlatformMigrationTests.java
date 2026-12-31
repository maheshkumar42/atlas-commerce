package com.atlascommerce;

import static org.assertj.core.api.Assertions.assertThat;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;

/** Every other test starts with an empty database, which hides problems with upgrades. */
@SpringBootTest
@Import(ServiceTestConfiguration.class)
class PlatformMigrationTests {

  @Autowired private Flyway flyway;
  @Autowired private JdbcClient jdbc;

  @Test
  void aServiceThatAlreadyRanGetsNewMigrationsOfThePlatform() {
    // The database as it was before version 2 of the platform existed.
    jdbc.sql("ALTER TABLE platform.outbox_event DROP COLUMN trace_parent").update();
    jdbc.sql("DELETE FROM flyway_schema_history WHERE version = '2'").update();

    assertThat(flyway.migrate().migrationsExecuted).isEqualTo(1);

    assertThat(jdbc.sql("SELECT trace_parent FROM platform.outbox_event").query().listOfRows())
        .isEmpty();
  }
}
