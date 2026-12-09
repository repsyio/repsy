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
package io.repsy.os.server.protocols.npm.protocol;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.http.HttpHeaders.AUTHORIZATION;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

import com.jayway.jsonpath.JsonPath;
import io.repsy.os.AbstractIT;
import io.repsy.os.server.protocols.shared.RetentionFixtures;
import io.repsy.os.server.protocols.shared.retention.facades.RetentionPolicyFacade;
import io.repsy.os.shared.user.entities.UserRole;
import io.repsy.protocols.shared.repo.dtos.RepoType;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

/**
 * RPS-2800: a retention run deletes npm versions through the panel's delete path. The rules keep
 * the newest versions of each package, the recent ones and the ones matching the keep pattern; a
 * version a dist-tag points to is never deleted; a scoped package is its own group. The packument
 * stops listing a deleted version and the repo's disk usage gives its bytes back.
 *
 * <p>Runs without a test transaction: the run commits each deletion and the usage is updated on an
 * {@code @Async} thread. It deletes the repos and the user it commits.
 */
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@DisplayName("npm retention policy (RPS-2800)")
class NpmRetentionIT extends AbstractIT {

  private static final String PACKAGE = "retention-demo";
  private static final String SCOPED = "@acme/widget";

  @Autowired private RetentionPolicyFacade retentionPolicyFacade;
  @Autowired private ObjectMapper objectMapper;

  private final List<UUID> createdRepoIds = new ArrayList<>();
  private final List<UUID> createdUserIds = new ArrayList<>();

  private RetentionFixtures retention;
  private String protocolToken;
  private String repoName;
  private UUID repoId;

  @BeforeEach
  void createRepo() throws Exception {
    final var user =
        this.userTxService.create(uniqueUsername("npm-ret"), UserRole.ADMIN, VALID_PASSWORD_HASH);
    this.createdUserIds.add(user.getId());

    this.protocolToken =
        this.protocolBearerTokenFor(this.userRepository.findById(user.getId()).orElseThrow());
    this.retention =
        new RetentionFixtures(
            this.mockMvc, this.jdbcTemplate, this.bearerTokenFor(user.getId(), user.getUsername()));
    this.repoName = uniqueRepoName("npm-ret");
    this.repoId = this.retention.createRepo(RepoType.NPM, this.repoName);
    this.createdRepoIds.add(this.repoId);
  }

  @AfterEach
  void deleteCommittedData() {
    // Every table that references a repo cascades on delete: packages, policy and run history.
    this.createdRepoIds.forEach(
        id -> {
          this.jdbcTemplate.update("delete from audit_event where repo_id = ?", id);
          this.jdbcTemplate.update("delete from repo where id = ?", id);
        });
    this.createdRepoIds.clear();
    this.deleteCommittedUsers(this.createdUserIds);
    this.createdUserIds.clear();
  }

  /** Publishes the version, then moves its publish time {@code daysAgo} days back. */
  private void publish(final String name, final String version, final int daysAgo)
      throws Exception {
    final var response =
        this.mockMvc
            .perform(
                put("/{repo}/{pkg}", this.repoName, name)
                    .header(AUTHORIZATION, this.protocolToken)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(
                        NpmPublishBodies.body(
                            this.objectMapper, this.repoName, name, version, Map.of()))
                    .with(protocolPort()))
            .andReturn()
            .getResponse();

    assertThat(response.getStatus()).as(response.getContentAsString()).isEqualTo(200);

    this.jdbcTemplate.update(
        """
        update npm_package_version set created_at = created_at - (? * interval '1 day')
        where version = ? and package_id in
          (select id from npm_package where repo_id = ? and name = ?)""",
        daysAgo,
        version,
        this.repoId,
        name.substring(name.indexOf('/') + 1));
  }

  private void addTag(final String name, final String tag, final String version) throws Exception {
    final var response =
        this.mockMvc
            .perform(
                put("/{repo}/-/package/{name}/dist-tags/{tag}", this.repoName, name, tag)
                    .header(AUTHORIZATION, this.protocolToken)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("\"" + version + "\"")
                    .with(protocolPort()))
            .andReturn()
            .getResponse();

    assertThat(response.getStatus()).as(response.getContentAsString()).isEqualTo(200);
  }

  private MockHttpServletResponse read(final String path) throws Exception {
    return this.mockMvc
        .perform(
            get("/{repo}/" + path, this.repoName)
                .header(AUTHORIZATION, this.protocolToken)
                .with(protocolPort()))
        .andReturn()
        .getResponse();
  }

  /** The versions the packument lists. */
  private List<String> packumentVersions(final String name) throws Exception {
    final var response = this.read(name);

    assertThat(response.getStatus()).as(response.getContentAsString()).isEqualTo(200);

    final Map<String, Object> versions = JsonPath.read(response.getContentAsString(), "$.versions");

    return List.copyOf(versions.keySet());
  }

  @Test
  @DisplayName(
      "a run deletes what the preview lists: old, untagged, unmatched versions past the newest")
  void runDeletesThePreviewedVersions() throws Exception {
    this.publish(PACKAGE, "0.9.0", 120);
    this.publish(PACKAGE, "1.0.0", 100);
    this.publish(PACKAGE, "1.1.0", 90);
    this.publish(PACKAGE, "1.2.0", 80);
    this.publish(PACKAGE, "1.3.0", 10);
    this.publish(PACKAGE, "2.0.0", 0);
    this.publish(SCOPED, "3.0.0", 60);
    this.publish(SCOPED, "4.0.0", 40);
    this.addTag(PACKAGE, "stable", "1.1.0");
    final var usageBefore = this.retention.settledDiskUsage(this.repoId);
    final var rules = RetentionFixtures.rules(1, 30, "1.0.0", false);
    this.retention.enablePolicy(this.repoName, rules);

    final var preview = this.retention.preview(this.repoName, rules);
    this.retentionPolicyFacade.runDuePolicies();

    assertThat(preview)
        .containsExactlyInAnyOrder(PACKAGE + "@0.9.0", PACKAGE + "@1.2.0", SCOPED + "@3.0.0");
    final var run = this.retention.onlyRun(this.repoName);
    assertThat(run)
        .containsEntry("status", "SUCCEEDED")
        .containsEntry("deletedVersions", 3)
        .containsEntry("failedVersions", 0);
    assertThat(this.retention.runVersions(this.repoName, run.get("id")))
        .containsExactlyInAnyOrderElementsOf(preview);
    assertThat(this.packumentVersions(PACKAGE))
        .containsExactlyInAnyOrder("1.0.0", "1.1.0", "1.3.0", "2.0.0");
    assertThat(this.packumentVersions(SCOPED)).containsExactly("4.0.0");
    assertThat(this.read(PACKAGE + "/-/" + PACKAGE + "-0.9.0.tgz").getStatus()).isEqualTo(404);
    assertThat(this.read(SCOPED + "/-/widget-3.0.0.tgz").getStatus()).isEqualTo(404);
    final var freedBytes = ((Number) run.get("freedBytes")).longValue();
    assertThat(freedBytes).isPositive();
    this.retention.awaitDiskUsage(this.repoId, usageBefore - freedBytes);
    this.assertOneRunEvent(freedBytes);
  }

  /**
   * The run is one audit event of the system with its counts (RPS-2847); the versions it deleted
   * are not recorded one by one.
   */
  private void assertOneRunEvent(final long freedBytes) {
    final var events =
        this.jdbcTemplate.queryForList(
            "select actor_type, channel, details from audit_event where repo_id = ? and action = ?",
            this.repoId,
            "retention-run.finish");

    assertThat(events)
        .singleElement()
        .satisfies(
            event -> {
              assertThat(event)
                  .containsEntry("actor_type", "SYSTEM")
                  .containsEntry("channel", "SCHEDULER");
              assertThat(String.valueOf(event.get("details")))
                  .contains("\"deletedVersions\":3", "\"freedBytes\":" + freedBytes);
            });
    assertThat(
            this.jdbcTemplate.queryForObject(
                "select count(*) from audit_event where repo_id = ? and action = ?",
                Long.class,
                this.repoId,
                "package.version.delete"))
        .isZero();
  }

  @Test
  @DisplayName("a prerelease-only run deletes old prereleases and keeps every release")
  void prereleaseOnlyRunKeepsReleases() throws Exception {
    this.publish(PACKAGE, "1.0.0", 50);
    this.publish(PACKAGE, "1.1.0-beta.1", 45);
    this.publish(PACKAGE, "1.1.0-beta.2", 44);
    this.publish(PACKAGE, "1.1.0-beta.3", 43);
    this.publish(PACKAGE, "1.1.0", 40);
    final var rules = RetentionFixtures.rules(1, 0, null, true);
    this.retention.enablePolicy(this.repoName, rules);

    final var preview = this.retention.preview(this.repoName, rules);
    this.retentionPolicyFacade.runDuePolicies();

    assertThat(preview).containsExactly(PACKAGE + "@1.1.0-beta.1", PACKAGE + "@1.1.0-beta.2");
    final var run = this.retention.onlyRun(this.repoName);
    assertThat(run).containsEntry("status", "SUCCEEDED").containsEntry("deletedVersions", 2);
    assertThat(this.packumentVersions(PACKAGE))
        .containsExactlyInAnyOrder("1.0.0", "1.1.0-beta.3", "1.1.0");
  }
}
