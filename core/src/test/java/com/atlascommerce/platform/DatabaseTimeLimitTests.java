package com.atlascommerce.platform;

import static org.assertj.core.api.Assertions.assertThat;

import com.atlascommerce.TestcontainersConfiguration;
import java.sql.SQLException;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;

@SpringBootTest
@Import(TestcontainersConfiguration.class)
class DatabaseTimeLimitTests {

  @Autowired private DataSource database;
  @Autowired private MigrationConfiguration migration;

  @Test
  void queriesEndBeforeTheGatewayGivesUp() throws SQLException {
    assertThat(limitOf(database)).isEqualTo("9s");
    try (var connection = database.getConnection()) {
      assertThat(connection.getNetworkTimeout()).isEqualTo(10_000);
    }
  }

  @Test
  void migrationsMayTakeLonger() throws SQLException {
    // Not the Flyway of this test, because Testcontainers gives it a connection of its own.
    var configuration = Flyway.configure().dataSource(database);
    migration.migrationsWithoutTimeLimit(database).customize(configuration);
    var migrations = configuration.getDataSource();

    assertThat(limitOf(migrations)).isEqualTo("0");
    try (var connection = migrations.getConnection()) {
      assertThat(connection.getNetworkTimeout()).isZero();
    }
  }

  private static String limitOf(DataSource database) {
    return JdbcClient.create(database).sql("SHOW statement_timeout").query(String.class).single();
  }
}
