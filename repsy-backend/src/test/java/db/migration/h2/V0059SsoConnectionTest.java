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
package db.migration.h2;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

/**
 * V0059 (RPS-2930) against an in-memory H2 database: the table holds one SSO connection at most.
 * {@code V0059SsoConnectionIT} proves the PostgreSQL twin.
 */
@DisplayName("V0059 adds sso_connection (H2)")
class V0059SsoConnectionTest {

  static final String INSERT =
      "insert into \"sso_connection\" (\"id\", \"protocol\", \"enabled\", \"require_sso\","
          + " \"created_at\", \"updated_at\") values (?, ?, true, false, CURRENT_TIMESTAMP,"
          + " CURRENT_TIMESTAMP)";

  private SingleConnectionDataSource dataSource;

  @BeforeEach
  void setUp() {
    this.dataSource =
        new SingleConnectionDataSource(
            "jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=PostgreSQL;DB_CLOSE_DELAY=-1",
            "sa",
            "",
            true);
  }

  @AfterEach
  void tearDown() {
    this.dataSource.destroy();
  }

  @Test
  @DisplayName("one connection is stored, a second one and an unknown protocol are refused")
  void holdsOneConnection() {
    Flyway.configure()
        .dataSource(this.dataSource)
        .locations("classpath:db/migration/h2")
        .schemas("public")
        .defaultSchema("public")
        .target("59")
        .load()
        .migrate();
    final var jdbc = new JdbcTemplate(this.dataSource);
    jdbc.execute("SET SCHEMA \"public\"");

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
