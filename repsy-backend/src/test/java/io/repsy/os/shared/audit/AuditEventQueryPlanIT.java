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
package io.repsy.os.shared.audit;

import static org.assertj.core.api.Assertions.assertThat;

import io.repsy.os.AbstractIT;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * The audit log lists (RPS-2848) are served from the {@code created_at} indexes of V0056 on a large
 * table: one million events, in the test's transaction (rolled back), analysed first. The queries
 * are the shape {@code AuditEventQueryService} sends: newest first, ties by id, one page.
 */
@DisplayName("Audit log queries use their indexes on one million events (RPS-2848)")
// Extended tier: edge, validation or boundary case (RPS-2732).
@Tag("extended")
class AuditEventQueryPlanIT extends AbstractIT {

  private static final String REPO_ID = "0190a000-0000-7000-8000-000000000001";

  private void seedMillion() {
    this.jdbcTemplate.execute(
        """
        insert into audit_event (id, created_at, actor_type, actor_name, channel, action,
          target_type, target_name, repo_id, repo_name, outcome)
        select uuidv7(), now() - make_interval(secs => g), 'USER', 'user' || (g % 500), 'PANEL',
          'repo.update', 'repo', 'r' || (g % 1000),
          ('0190a000-0000-7000-8000-' || lpad(to_hex(g % 1000 + 1), 12, '0'))::uuid,
          'r' || (g % 1000), 'SUCCESS'
        from generate_series(1, 1000000) g
        """);
    this.jdbcTemplate.execute("analyze audit_event");
  }

  private String plan(final String sql) {
    final List<String> lines = this.jdbcTemplate.queryForList("explain " + sql, String.class);
    return String.join("\n", lines);
  }

  @Test
  @DisplayName("the instance list and the per-repository list read their index, not the table")
  void listsUseTheirIndexes() {
    this.seedMillion();

    final var instance =
        this.plan(
            "select * from audit_event order by created_at desc, id desc"
                + " offset 0 rows fetch first 10 rows only");
    final var repo =
        this.plan(
            "select * from audit_event where repo_id = '"
                + REPO_ID
                + "' order by created_at desc, id desc offset 0 rows fetch first 10 rows only");
    final var window =
        this.plan(
            "select * from audit_event where created_at >= now() - interval '1 hour'"
                + " and created_at < now() order by created_at desc, id desc"
                + " offset 0 rows fetch first 10 rows only");

    assertThat(instance).contains("idx_audit_event__created_at").doesNotContain("Seq Scan");
    assertThat(repo).contains("idx_audit_event__repo_id_created_at").doesNotContain("Seq Scan");
    assertThat(window).contains("idx_audit_event__created_at").doesNotContain("Seq Scan");
  }
}
