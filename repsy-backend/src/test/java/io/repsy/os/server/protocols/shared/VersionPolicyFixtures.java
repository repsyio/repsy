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
package io.repsy.os.server.protocols.shared;

import io.repsy.protocols.shared.repo.dtos.VersionPolicy;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Sets the version policy of a repo (RPS-2785) straight in the {@code repo} table, for the {@code
 * *VersionPolicyIT} classes of each format. Inside a test transaction the caller re-reads the repo
 * afterwards ({@code reloadRepo}), so no stale entity of the persistence context is used.
 */
public final class VersionPolicyFixtures {

  /** The message of {@code versionPolicyViolated} in {@code messages.properties}. */
  public static final String VIOLATED_TEXT =
      "The version does not follow the version policy of this repository.";

  public static final String VIOLATED = "versionPolicyViolated";

  /** Accepts a plain {@code MAJOR.MINOR.PATCH} and refuses a pre-release such as {@code -rc.1}. */
  public static final String RELEASE_ONLY = "[0-9]+\\.[0-9]+\\.[0-9]+";

  private VersionPolicyFixtures() {
    throw new UnsupportedOperationException("Utility class");
  }

  public static void setPolicy(
      final JdbcTemplate jdbcTemplate,
      final UUID repoId,
      final VersionPolicy policy,
      final String pattern,
      final String exemptTags) {

    jdbcTemplate.update(
        "update repo set version_policy = ?, version_pattern = ?, version_policy_exempt_tags = ?"
            + " where id = ?",
        policy.name(),
        pattern,
        exemptTags,
        repoId);
  }

  public static void setPolicy(
      final JdbcTemplate jdbcTemplate,
      final UUID repoId,
      final VersionPolicy policy,
      final String pattern) {

    setPolicy(jdbcTemplate, repoId, policy, pattern, null);
  }

  public static void setSemVer(final JdbcTemplate jdbcTemplate, final UUID repoId) {
    setPolicy(jdbcTemplate, repoId, VersionPolicy.SEMVER, null, null);
  }
}
