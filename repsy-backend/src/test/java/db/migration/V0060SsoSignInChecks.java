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

import java.util.UUID;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * The checks of V0060 (RPS-2931), the same on H2 and PostgreSQL: a user without a password and
 * managed by the connection is stored, an identity is unique per connection and subject, and a
 * deleted connection takes its identities and leaves its users unmanaged.
 */
public final class V0060SsoSignInChecks {

  private V0060SsoSignInChecks() {}

  public static void check(final JdbcTemplate jdbc, final String now) {
    final var connectionId = UUID.randomUUID();
    final var userId = UUID.randomUUID();

    jdbc.update(
        "insert into \"sso_connection\" (\"id\", \"protocol\", \"enabled\", \"require_sso\","
            + " \"created_at\", \"updated_at\") values (?, 'OIDC', true, false, "
            + now
            + ", "
            + now
            + ")",
        connectionId);
    jdbc.update(
        "insert into \"users\" (\"id\", \"username\", \"role\", \"created_at\","
            + " \"sso_connection_id\") values (?, 'ada', 'USER', "
            + now
            + ", ?)",
        userId,
        connectionId);

    final var identity =
        "insert into \"sso_identity\" (\"id\", \"connection_id\", \"subject\", \"user_id\","
            + " \"email\", \"created_at\", \"last_login_at\") values (?, ?, 'subject-1', ?,"
            + " 'ada@example.com', "
            + now
            + ", "
            + now
            + ")";
    jdbc.update(identity, UUID.randomUUID(), connectionId, userId);

    final var secondId = UUID.randomUUID();

    assertThatThrownBy(() -> jdbc.update(identity, secondId, connectionId, userId))
        .isInstanceOf(DataIntegrityViolationException.class);
    assertThat(jdbc.queryForObject("select \"hash\" from \"users\"", String.class)).isNull();

    jdbc.update("delete from \"sso_connection\"");

    assertThat(jdbc.queryForObject("select count(*) from \"sso_identity\"", Integer.class))
        .isZero();
    assertThat(
            jdbc.queryForObject(
                "select \"sso_connection_id\" from \"users\" where \"id\" = ?", UUID.class, userId))
        .isNull();
  }
}
