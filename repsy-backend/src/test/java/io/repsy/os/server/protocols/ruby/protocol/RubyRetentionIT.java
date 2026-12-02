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
package io.repsy.os.server.protocols.ruby.protocol;

import static io.repsy.os.server.protocols.ruby.RubyGemFixtures.PUBLISH_PATH;
import static io.repsy.os.server.protocols.ruby.RubyGemFixtures.gem;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.http.HttpHeaders.AUTHORIZATION;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.repsy.os.server.protocols.shared.AbstractRetentionSourceIT;
import io.repsy.os.shared.repo.entities.Repo;
import io.repsy.protocols.shared.repo.dtos.RepoType;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;

/**
 * Each (version, platform) row of a gem is a version of its own for the policy; one of a platform
 * other than {@code ruby} shows as {@code <version>-<platform>}.
 */
@DisplayName("The retention policy of a Ruby repo (RPS-2800)")
class RubyRetentionIT extends AbstractRetentionSourceIT {

  private static final String GEM = "retention-gem";
  private static final String RUBY = "ruby";

  /** Pushes the version for the platform and dates it {@code days} days back. */
  private void publish(final Repo repo, final String version, final String platform, final int days)
      throws Exception {
    this.mockMvc
        .perform(
            post(PUBLISH_PATH, repo.getName())
                .header(AUTHORIZATION, this.protocolToken)
                .contentType(MediaType.APPLICATION_OCTET_STREAM)
                .content(gem(GEM, version, platform, "retention fixture"))
                .with(protocolPort()))
        .andExpect(status().isOk());
    this.jdbcTemplate.update(
        """
        update ruby_gem_version v set created_at = ? from ruby_gem g
          where g.id = v.gem_id and g.repo_id = ? and v.version = ? and v.platform = ?""",
        daysAgo(days),
        repo.getId(),
        version,
        platform);
  }

  private void publish(final Repo repo, final String version, final int days) throws Exception {
    this.publish(repo, version, RUBY, days);
  }

  /** The stored rows, written as the policy sees them. */
  private List<String> storedVersions(final Repo repo) {
    return this.jdbcTemplate.queryForList(
        """
        select case when v.platform = 'ruby' then v.version else v.version || '-' || v.platform end
          from ruby_gem_version v join ruby_gem g on g.id = v.gem_id
          where g.repo_id = ?""",
        String.class,
        repo.getId());
  }

  /** The versions the compact index {@code /info/<gem>} lists. */
  private List<String> indexVersions(final Repo repo) throws Exception {
    final var body =
        this.mockMvc
            .perform(
                get("/{repo}/info/{name}", repo.getName(), GEM)
                    .header(AUTHORIZATION, this.protocolToken)
                    .with(protocolPort()))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsString(StandardCharsets.UTF_8);

    return body.lines()
        .dropWhile(line -> !line.equals("---"))
        .skip(1)
        .map(line -> line.substring(0, line.indexOf(' ')))
        .toList();
  }

  @Test
  @DisplayName("keepLastN and keepDays delete old versions of every platform; index and usage too")
  void keepLastNAndKeepDaysDeleteTheOldVersions() throws Exception {
    final var repo = this.createRepo(RepoType.RUBY);
    this.publish(repo, "1.0.0", 90);
    this.publish(repo, "1.0.0", "java", 89);
    this.publish(repo, "1.1.0", 60);
    this.publish(repo, "1.2.0", 10);
    this.publish(repo, "1.2.0", "java", 10);
    this.publish(repo, "1.3.0", 5);
    this.publish(repo, "2.0.0", 0);
    this.publish(repo, "2.0.0", "java", 0);
    final var usageBefore = this.settledDiskUsage(repo);
    final var rules = rules(2, 30, null, false);
    this.enable(repo, rules);

    final var previewed = this.preview(repo, rules);
    this.run(repo);

    assertThat(previewed).containsExactly("1.0.0", "1.0.0-java", "1.1.0");
    assertThat(this.storedVersions(repo))
        .containsExactlyInAnyOrder("1.2.0", "1.2.0-java", "1.3.0", "2.0.0", "2.0.0-java");
    assertThat(this.indexVersions(repo))
        .containsExactlyInAnyOrder("1.2.0", "1.2.0-java", "1.3.0", "2.0.0", "2.0.0-java");
    final var run = this.lastRun(repo);
    assertThat(run)
        .containsEntry("status", "SUCCEEDED")
        .containsEntry("deletedVersions", 3)
        .containsEntry("failedVersions", 0);
    assertThat(this.runVersions(repo, run.get("id")))
        .containsExactlyInAnyOrderElementsOf(previewed);
    assertThat(freedBytes(run)).isPositive();
    this.awaitDiskUsage(repo, usageBefore - freedBytes(run));
  }

  @Test
  @DisplayName("each platform keeps its own newest builds, and a build is deleted alone")
  void eachPlatformKeepsItsOwnNewestBuilds() throws Exception {
    final var repo = this.createRepo(RepoType.RUBY);
    this.publish(repo, "1.0.0", "java", 90);
    this.publish(repo, "1.0.0", 5);
    this.publish(repo, "1.1.0", 1);
    this.publish(repo, "1.1.0", "java", 1);
    final var rules = rules(1, 30, null, false);
    this.enable(repo, rules);

    this.run(repo);

    assertThat(this.storedVersions(repo)).containsExactlyInAnyOrder("1.0.0", "1.1.0", "1.1.0-java");
    assertThat(this.indexVersions(repo)).containsExactlyInAnyOrder("1.0.0", "1.1.0", "1.1.0-java");
    assertThat(this.lastRun(repo)).containsEntry("deletedVersions", 1);
  }

  @Test
  @DisplayName("prereleaseOnly keeps the releases and keepVersionRegex keeps what it matches")
  void prereleaseOnlyAndKeepVersionRegexSpareTheirVersions() throws Exception {
    final var repo = this.createRepo(RepoType.RUBY);
    this.publish(repo, "1.0.0", 90);
    this.publish(repo, "1.1.0.beta.1", 80);
    this.publish(repo, "1.1.0.rc.1", 70);
    this.publish(repo, "1.1.0", 60);
    this.publish(repo, "2.0.0.alpha.1", 50);
    this.publish(repo, "2.0.0", 40);
    final var rules = rules(1, 0, ".*rc.*", true);
    this.enable(repo, rules);

    final var previewed = this.preview(repo, rules);
    this.run(repo);

    assertThat(previewed).containsExactly("1.1.0.beta.1");
    assertThat(this.storedVersions(repo))
        .containsExactlyInAnyOrder("1.0.0", "1.1.0.rc.1", "1.1.0", "2.0.0.alpha.1", "2.0.0");
    assertThat(this.indexVersions(repo)).doesNotContain("1.1.0.beta.1");
    assertThat(this.lastRun(repo))
        .containsEntry("status", "SUCCEEDED")
        .containsEntry("deletedVersions", 1);
  }
}
