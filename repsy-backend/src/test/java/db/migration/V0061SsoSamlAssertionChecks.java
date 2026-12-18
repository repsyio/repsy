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
 * The checks of V0061 (RPS-2932), the same on H2 and PostgreSQL: an assertion id is stored once.
 */
public final class V0061SsoSamlAssertionChecks {

  private V0061SsoSamlAssertionChecks() {}

  public static void check(final JdbcTemplate jdbc, final String now) {
    final var insert =
        "insert into \"sso_saml_assertion\" (\"id\", \"assertion_hash\", \"expires_at\")"
            + " values (?, 'hash-1', "
            + now
            + ")";
    jdbc.update(insert, UUID.randomUUID());

    final var secondId = UUID.randomUUID();

    assertThatThrownBy(() -> jdbc.update(insert, secondId))
        .isInstanceOf(DataIntegrityViolationException.class);
    assertThat(jdbc.queryForObject("select count(*) from \"sso_saml_assertion\"", Integer.class))
        .isOne();
  }
}
