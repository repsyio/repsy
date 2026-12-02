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
package io.repsy.os.server.protocols.golang.protocol;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.http.HttpHeaders.AUTHORIZATION;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.repsy.os.server.protocols.shared.AbstractRetentionSourceIT;
import io.repsy.os.shared.repo.entities.Repo;
import io.repsy.protocols.shared.repo.dtos.RepoType;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * The module path is the package; a version is a prerelease by SemVer without its {@code v}, so a
 * pseudo-version is one too.
 */
@DisplayName("The retention policy of a Go repo (RPS-2800)")
class GoRetentionIT extends AbstractRetentionSourceIT {

  private static final String MODULE = "example.com/retention";
  private static final String PSEUDO_VERSION = "v0.0.0-20240101120000-abcdef123456";

  private static byte[] moduleZip(final String version) {
    final var out = new ByteArrayOutputStream();

    try (final var zip = new ZipOutputStream(out)) {
      final var prefix = MODULE + "@" + version + "/";

      zip.putNextEntry(new ZipEntry(prefix + "go.mod"));
      zip.write(("module " + MODULE + "\n\ngo 1.21\n").getBytes(StandardCharsets.UTF_8));
      zip.closeEntry();
      zip.putNextEntry(new ZipEntry(prefix + "retention.go"));
      zip.write(("package retention // " + version + "\n").getBytes(StandardCharsets.UTF_8));
      zip.closeEntry();
    } catch (final IOException e) {
      throw new UncheckedIOException(e);
    }

    return out.toByteArray();
  }

  /** Uploads the version and dates it {@code days} days back. */
  private void publish(final Repo repo, final String version, final int days) throws Exception {
    this.mockMvc
        .perform(
            put("/{repo}/" + MODULE + "/@v/" + version, repo.getName())
                .header(AUTHORIZATION, this.protocolToken)
                .contentType("application/zip")
                .content(moduleZip(version))
                .with(protocolPort()))
        .andExpect(status().is2xxSuccessful());
    this.jdbcTemplate.update(
        """
        update go_module_version v set created_at = ? from go_module m
          where m.id = v.module_id and m.repo_id = ? and v.version = ?""",
        daysAgo(days),
        repo.getId(),
        version);
  }

  private List<String> storedVersions(final Repo repo) {
    return this.jdbcTemplate.queryForList(
        """
        select v.version from go_module_version v join go_module m on m.id = v.module_id
          where m.repo_id = ?""",
        String.class,
        repo.getId());
  }

  /** The versions {@code @v/list} lists. */
  private List<String> listedVersions(final Repo repo) throws Exception {
    return this.mockMvc
        .perform(
            get("/{repo}/" + MODULE + "/@v/list", repo.getName())
                .header(AUTHORIZATION, this.protocolToken)
                .with(protocolPort()))
        .andExpect(status().isOk())
        .andReturn()
        .getResponse()
        .getContentAsString(StandardCharsets.UTF_8)
        .lines()
        .filter(line -> !line.isBlank())
        .toList();
  }

  @Test
  @DisplayName("keepLastN and keepDays delete the old versions; the run, list and usage show it")
  void keepLastNAndKeepDaysDeleteTheOldVersions() throws Exception {
    final var repo = this.createRepo(RepoType.GOLANG);
    this.publish(repo, "v1.0.0", 90);
    this.publish(repo, "v1.1.0", 60);
    this.publish(repo, "v1.2.0", 10);
    this.publish(repo, "v1.3.0", 5);
    this.publish(repo, "v1.4.0", 0);
    final var usageBefore = this.settledDiskUsage(repo);
    final var rules = rules(2, 30, null, false);
    this.enable(repo, rules);

    final var previewed = this.preview(repo, rules);
    this.run(repo);

    assertThat(previewed).containsExactly("v1.0.0", "v1.1.0");
    assertThat(this.storedVersions(repo)).containsExactlyInAnyOrder("v1.2.0", "v1.3.0", "v1.4.0");
    assertThat(this.listedVersions(repo)).containsExactlyInAnyOrder("v1.2.0", "v1.3.0", "v1.4.0");
    final var run = this.lastRun(repo);
    assertThat(run)
        .containsEntry("status", "SUCCEEDED")
        .containsEntry("deletedVersions", 2)
        .containsEntry("failedVersions", 0);
    assertThat(this.runVersions(repo, run.get("id")))
        .containsExactlyInAnyOrderElementsOf(previewed);
    assertThat(freedBytes(run)).isPositive();
    this.awaitDiskUsage(repo, usageBefore - freedBytes(run));
  }

  @Test
  @DisplayName("prereleaseOnly takes pseudo-versions and prereleases, keepVersionRegex spares some")
  void prereleaseOnlyAndKeepVersionRegexSpareTheirVersions() throws Exception {
    final var repo = this.createRepo(RepoType.GOLANG);
    this.publish(repo, PSEUDO_VERSION, 95);
    this.publish(repo, "v1.0.0", 90);
    this.publish(repo, "v1.1.0-beta.1", 80);
    this.publish(repo, "v1.1.0-rc.1", 70);
    this.publish(repo, "v1.1.0", 60);
    this.publish(repo, "v1.2.0-alpha.1", 50);
    this.publish(repo, "v1.2.0", 40);
    final var rules = rules(1, 0, ".*-rc.*", true);
    this.enable(repo, rules);

    final var previewed = this.preview(repo, rules);
    this.run(repo);

    assertThat(previewed).containsExactly(PSEUDO_VERSION, "v1.1.0-beta.1");
    assertThat(this.storedVersions(repo))
        .containsExactlyInAnyOrder("v1.0.0", "v1.1.0-rc.1", "v1.1.0", "v1.2.0-alpha.1", "v1.2.0");
    assertThat(this.listedVersions(repo)).doesNotContain("v1.1.0-beta.1");
    assertThat(this.lastRun(repo))
        .containsEntry("status", "SUCCEEDED")
        .containsEntry("deletedVersions", 2);
  }
}
