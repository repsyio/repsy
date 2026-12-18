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
package db.migration;

import java.util.Map;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;

/**
 * V0060 (RPS-2931) on PostgreSQL: the same checks as the H2 twin. It owns its container and touches
 * no Spring context.
 */
// RPS-2730: a schema constraint of new tables, only relevant when the migration changes; see
// "Testing" in AGENTS.md. SsoOidcLoginIT runs the tables in every tier.
@Tag("extended")
@DisplayName("V0060 adds the SSO sign-in tables (PostgreSQL)")
class V0060SsoSignInIT {

  private static PostgreSQLContainer<?> postgres;

  @BeforeAll
  static void startDatabase() {
    postgres =
        new PostgreSQLContainer<>("postgres:18")
            .withDatabaseName("repsy")
            .withUsername("repsy")
            .withPassword("repsy123");
    postgres.start();
  }

  @AfterAll
  static void stopDatabase() {
    postgres.stop();
  }

  @Test
  @DisplayName(
      "a user without a password is stored, identities are unique and follow the connection")
  void storesTheSignIn() {
    final var dataSource =
        new DriverManagerDataSource(
            postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
    Flyway.configure()
        .dataSource(dataSource)
        .locations("classpath:db/migration/postgresql")
        .schemas("public")
        .defaultSchema("public")
        // V0044 and earlier build indexes CONCURRENTLY, which waits forever behind Flyway's own
        // transactional advisory lock (RPS-2112).
        .configuration(Map.of("flyway.postgresql.transactional.lock", "false"))
        .target("60")
        .load()
        .migrate();

    V0060SsoSignInChecks.check(new JdbcTemplate(dataSource), "now()");
  }
}
