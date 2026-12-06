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
package io.repsy.os.server.protocols.pypi.protocol;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.http.HttpHeaders.AUTHORIZATION;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import io.repsy.os.AbstractIT;
import io.repsy.os.server.protocols.shared.RetentionFixtures;
import io.repsy.os.server.protocols.shared.retention.facades.RetentionPolicyFacade;
import io.repsy.os.shared.user.entities.UserRole;
import io.repsy.protocols.shared.repo.dtos.RepoType;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockPart;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * RPS-2800: a retention run deletes PyPI releases through the panel's delete path. The rules keep
 * the newest releases of each package, the recent ones and the ones matching the keep pattern; the
 * run names a package by its normalized name; a PEP 440 pre or development release is a prerelease.
 * The simple index stops listing a deleted release and the repo's disk usage gives its bytes back.
 *
 * <p>Runs without a test transaction: the run commits each deletion and the usage is updated on an
 * {@code @Async} thread. It deletes the repos and the user it commits.
 */
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@DisplayName("PyPI retention policy (RPS-2800)")
class PypiRetentionIT extends AbstractIT {

  /** Published under this spelling; the panel and the run use the normalized one. */
  private static final String PACKAGE = "Retention_Demo";

  private static final String NORMALIZED = "retention-demo";
  private static final String OTHER = "other-pkg";

  @Autowired private RetentionPolicyFacade retentionPolicyFacade;

  private final List<UUID> createdRepoIds = new ArrayList<>();
  private final List<UUID> createdUserIds = new ArrayList<>();

  private RetentionFixtures retention;
  private String protocolToken;
  private String repoName;
  private UUID repoId;

  @BeforeEach
  void createRepo() throws Exception {
    final var user =
        this.userTxService.create(uniqueUsername("pypi-ret"), UserRole.ADMIN, VALID_PASSWORD_HASH);
    this.createdUserIds.add(user.getId());

    this.protocolToken =
        this.protocolBearerTokenFor(this.userRepository.findById(user.getId()).orElseThrow());
    this.retention =
        new RetentionFixtures(
            this.mockMvc, this.jdbcTemplate, this.bearerTokenFor(user.getId(), user.getUsername()));
    this.repoName = uniqueRepoName("pypi-ret");
    this.repoId = this.retention.createRepo(RepoType.PYPI, this.repoName);
    this.createdRepoIds.add(this.repoId);
  }

  @AfterEach
  void deleteCommittedData() {
    // Every table that references a repo cascades on delete: packages, policy and run history.
    this.createdRepoIds.forEach(
        id -> this.jdbcTemplate.update("delete from repo where id = ?", id));
    this.createdRepoIds.clear();
    this.deleteCommittedUsers(this.createdUserIds);
    this.createdUserIds.clear();
  }

  private static String fileName(final String name, final String version) {
    return name.toLowerCase(java.util.Locale.ROOT).replace('-', '_') + "-" + version + ".tar.gz";
  }

  /** Uploads an sdist of the release, then moves its publish time {@code daysAgo} days back. */
  private void publish(final String name, final String version, final int daysAgo)
      throws Exception {
    final var content = ("sdist of " + name + " " + version).getBytes(StandardCharsets.UTF_8);
    final var digest =
        HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content));
    final var part = new MockPart("content", fileName(name, version), content);

    final var response =
        this.mockMvc
            .perform(
                post("/{repo}/", this.repoName)
                    .contentType(MediaType.MULTIPART_FORM_DATA)
                    .with(
                        request -> {
                          request.addPart(part);
                          return request;
                        })
                    .param(":action", "file_upload")
                    .param("name", name)
                    .param("version", version)
                    .param("sha256_digest", digest)
                    .header(AUTHORIZATION, this.protocolToken)
                    .with(protocolPort()))
            .andReturn()
            .getResponse();

    assertThat(response.getStatus()).as(response.getContentAsString()).isEqualTo(200);

    this.jdbcTemplate.update(
        """
        update pypi_release set created_at = created_at - (? * interval '1 day')
        where version = ? and package_id in
          (select id from pypi_package where repo_id = ? and normalized_name = ?)""",
        daysAgo,
        version,
        this.repoId,
        name.toLowerCase(java.util.Locale.ROOT).replace('_', '-'));
  }

  /** The project page of the simple index. */
  private String simpleIndex(final String normalizedName) throws Exception {
    final var response =
        this.mockMvc
            .perform(
                get("/{repo}/simple/{name}/", this.repoName, normalizedName)
                    .header(AUTHORIZATION, this.protocolToken)
                    .with(protocolPort()))
            .andReturn()
            .getResponse();

    assertThat(response.getStatus()).isEqualTo(200);

    return response.getContentAsString(StandardCharsets.UTF_8);
  }

  @Test
  @DisplayName(
      "a run deletes what the preview lists: old, unmatched releases past the newest of each")
  void runDeletesThePreviewedReleases() throws Exception {
    this.publish(PACKAGE, "0.9.0", 120);
    this.publish(PACKAGE, "1.0.0", 100);
    this.publish(PACKAGE, "1.1.0", 90);
    this.publish(PACKAGE, "1.2.0", 80);
    this.publish(PACKAGE, "1.3.0", 10);
    this.publish(PACKAGE, "2.0.0", 0);
    this.publish(OTHER, "3.0.0", 60);
    this.publish(OTHER, "4.0.0", 40);
    final var usageBefore = this.retention.settledDiskUsage(this.repoId);
    final var rules = RetentionFixtures.rules(1, 30, "1.0.0", false);
    this.retention.enablePolicy(this.repoName, rules);

    final var preview = this.retention.preview(this.repoName, rules);
    this.retentionPolicyFacade.runDuePolicies();

    assertThat(preview)
        .containsExactlyInAnyOrder(
            NORMALIZED + "@0.9.0", NORMALIZED + "@1.1.0", NORMALIZED + "@1.2.0", OTHER + "@3.0.0");
    final var run = this.retention.onlyRun(this.repoName);
    assertThat(run)
        .containsEntry("status", "SUCCEEDED")
        .containsEntry("deletedVersions", 4)
        .containsEntry("failedVersions", 0);
    assertThat(this.retention.runVersions(this.repoName, run.get("id")))
        .containsExactlyInAnyOrderElementsOf(preview);
    assertThat(this.simpleIndex(NORMALIZED))
        .contains(fileName(PACKAGE, "1.0.0"), fileName(PACKAGE, "1.3.0"))
        .contains(fileName(PACKAGE, "2.0.0"))
        .doesNotContain(fileName(PACKAGE, "0.9.0"), fileName(PACKAGE, "1.1.0"))
        .doesNotContain(fileName(PACKAGE, "1.2.0"));
    assertThat(this.simpleIndex(OTHER))
        .contains(fileName(OTHER, "4.0.0"))
        .doesNotContain(fileName(OTHER, "3.0.0"));
    final var freedBytes = ((Number) run.get("freedBytes")).longValue();
    assertThat(freedBytes).isPositive();
    this.retention.awaitDiskUsage(this.repoId, usageBefore - freedBytes);
  }

  @Test
  @DisplayName("a prerelease-only run deletes old pre and dev releases and keeps every final one")
  void prereleaseOnlyRunKeepsFinalReleases() throws Exception {
    this.publish(PACKAGE, "1.0.0", 50);
    this.publish(PACKAGE, "1.1.0.dev1", 46);
    this.publish(PACKAGE, "1.1.0b1", 45);
    this.publish(PACKAGE, "1.1.0rc1", 43);
    this.publish(PACKAGE, "1.1.0", 40);
    final var rules = RetentionFixtures.rules(1, 0, null, true);
    this.retention.enablePolicy(this.repoName, rules);

    final var preview = this.retention.preview(this.repoName, rules);
    this.retentionPolicyFacade.runDuePolicies();

    assertThat(preview).containsExactly(NORMALIZED + "@1.1.0.dev1", NORMALIZED + "@1.1.0b1");
    final var run = this.retention.onlyRun(this.repoName);
    assertThat(run).containsEntry("status", "SUCCEEDED").containsEntry("deletedVersions", 2);
    assertThat(this.simpleIndex(NORMALIZED))
        .contains(fileName(PACKAGE, "1.0.0"), fileName(PACKAGE, "1.1.0rc1"))
        .contains(fileName(PACKAGE, "1.1.0"))
        .doesNotContain(fileName(PACKAGE, "1.1.0.dev1"), fileName(PACKAGE, "1.1.0b1"));
  }
}
