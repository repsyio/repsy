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

import com.jayway.jsonpath.JsonPath;
import io.repsy.protocols.shared.repo.dtos.RepoType;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import org.jspecify.annotations.Nullable;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/**
 * The panel side of a retention policy (RPS-2799, RPS-2800) for the {@code *RetentionIT} classes of
 * each format: creates a repo, turns its policy on with given rules, previews and reads the run
 * history, and reads the repo's disk usage once the {@code @Async} usage updates have landed. The
 * caller runs without a test transaction and deletes the repo it created.
 */
public final class RetentionFixtures {

  private static final int API_PORT = 8080;
  private static final Duration ASYNC_TIMEOUT = Duration.ofSeconds(15);
  private static final String POLICY = "/api/repos/{repo}/retention-policy";

  private final MockMvc mockMvc;
  private final JdbcTemplate jdbcTemplate;
  private final String panelToken;

  public RetentionFixtures(
      final MockMvc mockMvc, final JdbcTemplate jdbcTemplate, final String panelToken) {
    this.mockMvc = mockMvc;
    this.jdbcTemplate = jdbcTemplate;
    this.panelToken = panelToken;
  }

  /** The rules of a policy, as the body of {@code PUT} and {@code actions/preview}. */
  public static String rules(
      final int keepLastN,
      final int keepDays,
      final @Nullable String keepVersionRegex,
      final boolean prereleaseOnly) {

    final var keep =
        keepVersionRegex == null ? "" : ",\"keepVersionRegex\":\"" + keepVersionRegex + "\"";

    return ("{\"cadence\":\"DAILY\",\"packageRegex\":\".*\",\"keepLastN\":%d,\"keepDays\":%d,"
            + "\"prereleaseOnly\":%s%s}")
        .formatted(keepLastN, keepDays, prereleaseOnly, keep);
  }

  /** Creates the repo through {@code POST /api/repos}, without security scans; returns its id. */
  public UUID createRepo(final RepoType type, final String name) throws Exception {
    final var response =
        this.call(
            post("/api/repos")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"%s\",\"type\":\"%s\"}".formatted(name, type.name())));

    assertThat(response.getStatus()).as(response.getContentAsString()).isEqualTo(201);

    final var id =
        this.jdbcTemplate.queryForObject("select id from repo where name = ?", UUID.class, name);
    this.jdbcTemplate.update("update repo set security_scan_enabled = false where id = ?", id);

    return id;
  }

  /** Turns the policy on, which makes it due now, and sets its rules. */
  public void enablePolicy(final String repoName, final String rules) throws Exception {
    final var enabled =
        this.call(
            patch(POLICY + "/status", repoName)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"enabled\":true}"));

    assertThat(enabled.getStatus()).as(enabled.getContentAsString()).isEqualTo(200);

    final var updated =
        this.call(put(POLICY, repoName).contentType(MediaType.APPLICATION_JSON).content(rules));

    assertThat(updated.getStatus()).as(updated.getContentAsString()).isEqualTo(200);
  }

  /** The versions {@code actions/preview} lists, as {@code package@version}. */
  public List<String> preview(final String repoName, final String rules) throws Exception {
    final var response =
        this.call(
            post(POLICY + "/actions/preview", repoName)
                .contentType(MediaType.APPLICATION_JSON)
                .content(rules));

    assertThat(response.getStatus()).as(response.getContentAsString()).isEqualTo(200);

    return coordinates(response.getContentAsString(), "$.versions");
  }

  /** The only run of the repo's history. */
  public Map<String, Object> onlyRun(final String repoName) throws Exception {
    final var response = this.call(get(POLICY + "/runs", repoName));
    final var body = response.getContentAsString();

    assertThat(response.getStatus()).as(body).isEqualTo(200);
    assertThat(JsonPath.<Integer>read(body, "$.page.totalElements")).as(body).isEqualTo(1);

    return JsonPath.read(body, "$.content[0]");
  }

  /** The versions the run deleted, as {@code package@version}. */
  public List<String> runVersions(final String repoName, final Object runId) throws Exception {
    final var response =
        this.call(get(POLICY + "/runs/{runId}/versions", repoName, runId).param("size", "100"));

    assertThat(response.getStatus()).as(response.getContentAsString()).isEqualTo(200);

    return coordinates(response.getContentAsString(), "$.content");
  }

  /**
   * The disk usage of the repo once it has stopped changing: every publish updates it on an
   * {@code @Async} thread.
   */
  public long settledDiskUsage(final UUID repoId) {
    final var last = new AtomicLong(-1);

    await()
        .atMost(ASYNC_TIMEOUT)
        .pollInterval(Duration.ofMillis(250))
        .until(
            () -> {
              final var now = this.diskUsage(repoId);
              return now > 0 && now == last.getAndSet(now);
            });

    return last.get();
  }

  /** Waits until the repo's disk usage is the given value. */
  public void awaitDiskUsage(final UUID repoId, final long expected) {
    await()
        .atMost(ASYNC_TIMEOUT)
        .untilAsserted(() -> assertThat(this.diskUsage(repoId)).isEqualTo(expected));
  }

  private long diskUsage(final UUID repoId) {
    final var usage =
        this.jdbcTemplate.queryForObject(
            "select disk_usage from repo where id = ?", Long.class, repoId);

    return usage == null ? 0 : usage;
  }

  private static List<String> coordinates(final String body, final String path) {
    final List<Map<String, Object>> items = JsonPath.read(body, path);

    return items.stream().map(item -> item.get("packageName") + "@" + item.get("version")).toList();
  }

  private MockHttpServletResponse call(final MockHttpServletRequestBuilder request)
      throws Exception {
    return this.mockMvc
        .perform(
            request
                .header(AUTHORIZATION, this.panelToken)
                .with(
                    r -> {
                      r.setLocalPort(API_PORT);
                      return r;
                    }))
        .andReturn()
        .getResponse();
  }
}
