package com.atlascommerce.platform;

import javax.sql.DataSource;
import org.springframework.boot.flyway.autoconfigure.FlywayConfigurationCustomizer;
import org.springframework.boot.jdbc.DataSourceBuilder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.datasource.SimpleDriverDataSource;

/** Requests must be fast, but a migration may take minutes. */
@Configuration(proxyBeanMethods = false)
class MigrationConfiguration {

  /** Has the same address and user, but not the time limits from "atlas-platform.yaml". */
  @Bean
  FlywayConfigurationCustomizer migrationsWithoutTimeLimit(DataSource database) {
    var unlimited =
        DataSourceBuilder.derivedFrom(database).type(SimpleDriverDataSource.class).build();
    return configuration -> configuration.dataSource(unlimited);
  }
}
