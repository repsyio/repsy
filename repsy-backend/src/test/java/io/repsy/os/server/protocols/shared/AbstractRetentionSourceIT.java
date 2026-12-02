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

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.http.HttpHeaders.AUTHORIZATION;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import io.repsy.os.AbstractIT;
import io.repsy.os.server.protocols.shared.retention.services.RetentionPolicyFacade;
import io.repsy.os.shared.repo.entities.Repo;
import io.repsy.os.shared.user.entities.UserRole;
import io.repsy.protocols.shared.repo.dtos.RepoType;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * What the retention ITs of the formats share (RPS-2800): a committed repo and admin, the panel
 * calls of the retention policy and the repo's disk usage.
 *
 * <p>No test transaction: a publish commits rows that the retention run, a scheduler pass, deletes
 * in transactions of its own, and {@code UsageUpdateService} is {@code @Async}. Each test deletes
 * the repos and the user it committed; the packages, the policy and its runs cascade with the repo.
 */
@Transactional(propagation = Propagation.NOT_SUPPORTED)
public abstract class AbstractRetentionSourceIT extends AbstractIT {

  private static final String BASE = "/api/repos/{repoName}/retention-policy";
  private static final Duration USAGE_TIMEOUT = Duration.ofSeconds(10);

  @Autowired private RetentionPolicyFacade retentionPolicyFacade;

  private final List<UUID> createdRepoIds = new ArrayList<>();
  private final List<UUID> createdUserIds = new ArrayList<>();

  /** A panel token of the committed admin. */
  protected String panelToken;

  /** A protocol token of the committed admin. */
  protected String protocolToken;

  @BeforeEach
  void createAdmin() {
    final var info =
        this.userTxService.create(uniqueUsername("retention"), UserRole.ADMIN, VALID_PASSWORD_HASH);
    this.createdUserIds.add(info.getId());
    final var user = this.userRepository.findById(info.getId()).orElseThrow();

    this.panelToken = this.bearerTokenFor(user.getId(), user.getUsername());
    this.protocolToken = this.protocolBearerTokenFor(user);
  }

  @AfterEach
  void deleteCommittedData() {
    this.createdRepoIds.forEach(
        id -> this.jdbcTemplate.update("delete from repo where id = ?", id));
    this.createdRepoIds.clear();
    this.deleteCommittedUsers(this.createdUserIds);
    this.createdUserIds.clear();
  }

  /** A public repo created through {@code POST /api/repos}, without the vulnerability scan. */
  protected Repo createRepo(final RepoType type) throws Exception {
    final var name = uniqueRepoName("retention");

    this.perform(
            post("/api/repos")
                .header(AUTHORIZATION, this.panelToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    "{\"name\":\"%s\",\"type\":\"%s\",\"privateRepo\":false}"
                        .formatted(name, type.name())))
        .andExpect(status().isCreated());

    final var repo = this.repoRepository.findByName(name).orElseThrow();
    this.createdRepoIds.add(repo.getId());
    this.disableSecurityScan(repo.getId());

    return repo;
  }

  /** The {@code created_at} of a version published {@code days} days ago. */
  protected static Timestamp daysAgo(final int days) {
    return Timestamp.from(Instant.now().minus(Duration.ofDays(days)));
  }

  /** A {@code RetentionPolicyForm} body that matches every package. */
  protected static String rules(
      final int keepLastN,
      final int keepDays,
      final @Nullable String keepVersionRegex,
      final boolean prereleaseOnly) {

    final var keepVersion =
        keepVersionRegex == null ? "" : ",\"keepVersionRegex\":\"" + keepVersionRegex + "\"";

    return """
        {"cadence":"DAILY","packageRegex":".*","keepLastN":%d,"keepDays":%d,\
        "prereleaseOnly":%b%s}"""
        .formatted(keepLastN, keepDays, prereleaseOnly, keepVersion);
  }

  /** Enables the policy of the repo and gives it the rules. */
  protected void enable(final Repo repo, final String rules) throws Exception {
    this.perform(
            patch(BASE + "/status", repo.getName())
                .header(AUTHORIZATION, this.panelToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"enabled\":true}"))
        .andExpect(status().isOk());
    this.perform(
            put(BASE, repo.getName())
                .header(AUTHORIZATION, this.panelToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content(rules))
        .andExpect(status().isOk());
  }

  /** The versions the preview of the rules lists, oldest first. */
  protected List<String> preview(final Repo repo, final String rules) throws Exception {
    final var body =
        this.perform(
                post(BASE + "/actions/preview", repo.getName())
                    .header(AUTHORIZATION, this.panelToken)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(rules))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsString(StandardCharsets.UTF_8);

    return JsonPath.read(body, "$.versions[*].version");
  }

  /** Requests a run of the policy and runs the scheduler pass that takes it. */
  protected void run(final Repo repo) throws Exception {
    this.perform(post(BASE + "/actions/run", repo.getName()).header(AUTHORIZATION, this.panelToken))
        .andExpect(status().isAccepted());
    this.retentionPolicyFacade.runDuePolicies();
  }

  /** The newest run of the repo's policy, as {@code GET .../runs} lists it. */
  protected Map<String, Object> lastRun(final Repo repo) throws Exception {
    final var body =
        this.perform(get(BASE + "/runs", repo.getName()).header(AUTHORIZATION, this.panelToken))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsString(StandardCharsets.UTF_8);
    final List<Map<String, Object>> runs = JsonPath.read(body, "$.content");

    assertThat(runs).isNotEmpty();

    return runs.getFirst();
  }

  /** The versions a run deleted, as {@code GET .../runs/{runId}/versions} lists them. */
  protected List<String> runVersions(final Repo repo, final Object runId) throws Exception {
    final var body =
        this.perform(
                get(BASE + "/runs/{runId}/versions", repo.getName(), runId)
                    .header(AUTHORIZATION, this.panelToken))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsString(StandardCharsets.UTF_8);

    return JsonPath.read(body, "$.content[*].version");
  }

  /** The bytes the run freed, as a long whatever size the JSON number has. */
  protected static long freedBytes(final Map<String, Object> run) {
    return ((Number) run.get("freedBytes")).longValue();
  }

  /** The repo's disk usage once the {@code @Async} usage updates of its publishes have landed. */
  protected long settledDiskUsage(final Repo repo) {
    final var last = new AtomicLong(-1L);

    await()
        .atMost(USAGE_TIMEOUT)
        .pollInterval(Duration.ofMillis(250))
        .until(
            () -> {
              final var current = this.diskUsage(repo);
              final var settled = current > 0 && current == last.get();
              last.set(current);
              return settled;
            });

    return last.get();
  }

  /** Waits until the repo's disk usage is the expected one and fails when it never gets there. */
  protected void awaitDiskUsage(final Repo repo, final long expected) {
    await().atMost(USAGE_TIMEOUT).until(() -> this.diskUsage(repo) == expected);
  }

  private long diskUsage(final Repo repo) {
    final Long usage =
        this.jdbcTemplate.queryForObject(
            "select disk_usage from repo where id = ?", Long.class, repo.getId());

    return usage == null ? 0L : usage;
  }
}
