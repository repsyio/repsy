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
package io.repsy.os.shared.backup;

import io.repsy.os.shared.backup.dumpers.PostgresDatabaseDumper;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.Map;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.springframework.context.ApplicationContextInitializer;
import org.springframework.context.ConfigurableApplicationContext;
import org.testcontainers.containers.PostgreSQLContainer;

/**
 * The backup and restore of RPS-2971 on PostgreSQL ({@code pg_dump} and {@code pg_restore}), with a
 * container of its own: the restore needs a second, empty database, which the shared one of the
 * other integration tests is not.
 */
@DisplayName("Database backup and restore on PostgreSQL, through S3 (RPS-2971)")
class PostgresDatabaseRestoreIT extends AbstractDatabaseRestoreIT {

  private static final String USER = "repsy";
  private static final String PASSWORD = "repsy-backup-it";

  private static final PostgreSQLContainer<?> POSTGRES =
      new PostgreSQLContainer<>("postgres:18")
          .withDatabaseName("source")
          .withUsername(USER)
          .withPassword(PASSWORD)
          .withCommand("postgres", "-c", "fsync=off");

  @BeforeAll
  static void startPostgres() throws SQLException {
    POSTGRES.start();

    try (var connection = DriverManager.getConnection(POSTGRES.getJdbcUrl(), USER, PASSWORD);
        var statement = connection.createStatement()) {
      statement.execute("CREATE DATABASE target");
    }
  }

  @AfterAll
  static void stopPostgres() {
    POSTGRES.stop();
  }

  @Override
  protected Map<String, String> sourceDatabase() {
    return database("source");
  }

  @Override
  protected Map<String, String> targetDatabase() {
    return database("target");
  }

  @Override
  protected String dialect() {
    return PostgresDatabaseDumper.DUMP_DIALECT;
  }

  @Override
  protected ApplicationContextInitializer<ConfigurableApplicationContext> initializer() {
    return context ->
        context
            .getBeanFactory()
            .registerSingleton("postgresClientRunner", new ContainerPostgresClientRunner(POSTGRES));
  }

  private static Map<String, String> database(final String name) {
    return Map.of(
        "spring.datasource.url",
        "jdbc:postgresql://%s:%d/%s"
            .formatted(POSTGRES.getHost(), POSTGRES.getMappedPort(5432), name),
        "spring.datasource.username",
        USER,
        "spring.datasource.password",
        PASSWORD);
  }
}
