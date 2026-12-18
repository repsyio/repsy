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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Map;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;

/**
 * V0059 (RPS-2930) on PostgreSQL: the table holds one SSO connection at most, and no other protocol
 * than OIDC or SAML. It owns its container and touches no Spring context.
 */
// RPS-2730: a schema constraint of a new table, only relevant when the migration changes; see
// "Testing" in AGENTS.md. SsoConnectionIT runs the table in every tier.
@Tag("extended")
@DisplayName("V0059 adds sso_connection (PostgreSQL)")
class V0059SsoConnectionIT {

  private static final String INSERT =
      "insert into \"sso_connection\" (\"id\", \"protocol\", \"enabled\", \"require_sso\","
          + " \"created_at\", \"updated_at\") values (?, ?, true, false, now(), now())";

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
  @DisplayName("one connection is stored, a second one and an unknown protocol are refused")
  void holdsOneConnection() {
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
        .target("59")
        .load()
        .migrate();
    final var jdbc = new JdbcTemplate(dataSource);

    jdbc.update(INSERT, UUID.randomUUID(), "OIDC");

    final var secondId = UUID.randomUUID();
    final var otherId = UUID.randomUUID();

    assertThat(jdbc.queryForObject("select \"singleton\" from \"sso_connection\"", Boolean.class))
        .isTrue();
    assertThat(
            jdbc.queryForObject("select \"allowed_domains\" from \"sso_connection\"", String.class))
        .isEmpty();
    assertThatThrownBy(() -> jdbc.update(INSERT, secondId, "SAML"))
        .isInstanceOf(DataIntegrityViolationException.class);
    jdbc.update("delete from \"sso_connection\"");
    assertThatThrownBy(() -> jdbc.update(INSERT, otherId, "LDAP"))
        .isInstanceOf(DataIntegrityViolationException.class);
  }
}
