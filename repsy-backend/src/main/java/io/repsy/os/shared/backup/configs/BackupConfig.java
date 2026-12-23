/*
 * Copyright 2026 the original author or authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package io.repsy.os.shared.backup.configs;

import io.repsy.os.shared.backup.contracts.DatabaseDumper;
import io.repsy.os.shared.backup.dumpers.H2DatabaseDumper;
import io.repsy.os.shared.backup.dumpers.PostgresClientRunner;
import io.repsy.os.shared.backup.dumpers.PostgresDatabaseDumper;
import io.repsy.os.shared.backup.services.DatabaseRestoreService;
import javax.sql.DataSource;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.flyway.autoconfigure.FlywayMigrationStrategy;
import org.springframework.boot.jdbc.autoconfigure.JdbcConnectionDetails;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * The database backup and its restore (RPS-2971): the dumper of the database in use, and the
 * migration strategy that restores a backup into the empty database before Flyway migrates it.
 */
@Configuration
@EnableConfigurationProperties(BackupProperties.class)
public class BackupConfig {

  private static final String POSTGRES_URL = "jdbc:postgresql:";

  @Bean
  @ConditionalOnMissingBean
  public PostgresClientRunner postgresClientRunner() {
    return new PostgresClientRunner();
  }

  /** The dumper of the database the application uses: PostgreSQL, or else the embedded H2. */
  @Bean
  public DatabaseDumper databaseDumper(
      final DataSource dataSource,
      final JdbcConnectionDetails connection,
      final BackupProperties properties,
      final PostgresClientRunner runner) {
    final var url = connection.getJdbcUrl();

    if (url.startsWith(POSTGRES_URL)) {
      return new PostgresDatabaseDumper(
          PostgresDatabaseDumper.Connection.parse(
              url, connection.getUsername(), connection.getPassword()),
          properties.postgres(),
          runner);
    }

    return new H2DatabaseDumper(dataSource);
  }

  /** Restores the backup of {@code REPSY_BACKUP_RESTORE}, if one is named, then migrates. */
  @Bean
  public FlywayMigrationStrategy flywayMigrationStrategy(final DatabaseRestoreService restore) {
    return flyway -> {
      restore.restoreIfRequested(flyway);
      flyway.migrate();
    };
  }
}
