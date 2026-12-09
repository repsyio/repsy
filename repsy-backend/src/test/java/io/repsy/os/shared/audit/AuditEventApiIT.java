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
import static org.springframework.http.HttpHeaders.AUTHORIZATION;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.repsy.os.AbstractIT;
import io.repsy.os.shared.audit.services.AuditEventExportService;
import io.repsy.os.shared.repo.entities.Repo;
import io.repsy.protocols.shared.repo.dtos.RepoType;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpMethod;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

/**
 * The read-only panel API of the audit log (RPS-2848). The events are inserted and committed with
 * JDBC (an export is written on another thread, which does not see the test's transaction), named
 * with a prefix of this run, and deleted afterwards.
 */
@DisplayName("Audit log API")
class AuditEventApiIT extends AbstractIT {

  private static final String EVENTS = "/api/audit-events";
  private static final String EXPORT = "/api/audit-events/export";
  private static final Instant T0 = Instant.parse("2026-11-01T10:00:00Z");

  @Autowired private PlatformTransactionManager transactionManager;
  @Autowired private ObjectMapper objectMapper;

  private final List<UUID> eventIds = new ArrayList<>();
  private String prefix = "";

  @BeforeEach
  void pickPrefix() {
    this.prefix = "aud" + UUID.randomUUID().toString().substring(0, 8);
  }

  @AfterEach
  void deleteOwnEvents() {
    this.newTransaction()
        .executeWithoutResult(
            _ ->
                this.eventIds.forEach(
                    id -> this.jdbcTemplate.update("delete from audit_event where id = ?", id)));
  }

  private TransactionTemplate newTransaction() {
    final var template = new TransactionTemplate(this.transactionManager);
    template.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    return template;
  }

  /** One committed event of an actor of this run, {@code minutes} after {@link #T0}. */
  private UUID insert(
      final int minutes,
      final String actor,
      final String action,
      final String target,
      final String outcome,
      final @Nullable Repo repo) {

    final var id = UUID.randomUUID();
    this.newTransaction()
        .executeWithoutResult(
            _ ->
                this.jdbcTemplate.update(
                    """
                    insert into audit_event (id, created_at, actor_type, actor_name, channel,
                      source_ip, user_agent, action, target_type, target_name, repo_id, repo_name,
                      outcome, details)
                    values (?, ?, 'USER', ?, 'PANEL', '203.0.113.7', 'it', ?, 'repo', ?, ?, ?, ?,
                      '{"from":"a","to":"b"}')
                    """,
                    id,
                    Timestamp.from(T0.plus(minutes, ChronoUnit.MINUTES)),
                    this.prefix + "-" + actor,
                    action,
                    target,
                    repo == null ? null : repo.getId(),
                    repo == null ? null : repo.getName(),
                    outcome));
    this.eventIds.add(id);
    return id;
  }

  private UUID insert(final int minutes, final String actor, final String action) {
    return this.insert(minutes, actor, action, "t-" + minutes, "SUCCESS", null);
  }

  private MockHttpServletResponse call(final MockHttpServletRequestBuilder request)
      throws Exception {
    return this.perform(request).andReturn().getResponse();
  }

  private List<Map<String, Object>> contentOf(final MockHttpServletResponse response)
      throws Exception {
    assertThat(response.getStatus()).as(response.getContentAsString()).isEqualTo(200);
    final Map<String, Object> page =
        this.objectMapper.readValue(response.getContentAsString(), new TypeReference<>() {});
    @SuppressWarnings("unchecked")
    final var content = (List<Map<String, Object>>) page.get("content");
    return content;
  }

  private List<String> actorsOf(final MockHttpServletResponse response) throws Exception {
    return this.contentOf(response).stream()
        .map(item -> String.valueOf(item.get("actorName")).substring(this.prefix.length() + 1))
        .toList();
  }

  private MockHttpServletRequestBuilder listMine(final String token) {
    return get(EVENTS).header(AUTHORIZATION, token).param("q", this.prefix);
  }

  @Test
  @DisplayName("an ADMIN lists the events newest first, with every field and the details")
  void adminListsEvents() throws Exception {
    final var repo = this.seedRepo(RepoType.NPM, uniqueRepoName("audit-api"));
    this.insert(1, "alice", "repo.create", "first", "SUCCESS", repo);
    this.insert(2, "bob", "auth.login");

    final var content = this.contentOf(this.call(this.listMine(this.adminBearerToken())));

    assertThat(content).hasSize(2);
    assertThat(content.get(0)).containsEntry("actorName", this.prefix + "-bob");
    assertThat(content.get(1))
        .containsEntry("action", "repo.create")
        .containsEntry("actorType", "USER")
        .containsEntry("channel", "PANEL")
        .containsEntry("sourceIp", "203.0.113.7")
        .containsEntry("targetName", "first")
        .containsEntry("repoName", repo.getName())
        .containsEntry("outcome", "SUCCESS")
        .containsEntry("details", Map.of("from", "a", "to", "b"));
  }

  @Test
  @DisplayName("a USER is answered 403 and a caller without credentials 401")
  void onlyAnAdminReads() throws Exception {
    this.perform(get(EVENTS).header(AUTHORIZATION, this.userBearerToken()))
        .andExpect(status().isForbidden());
    this.perform(get(EXPORT).header(AUTHORIZATION, this.userBearerToken()))
        .andExpect(status().isForbidden());
    this.perform(get(EVENTS)).andExpect(status().isUnauthorized());
    this.perform(get(EXPORT)).andExpect(status().isUnauthorized());
  }

  @Test
  @DisplayName("every filter narrows the list")
  void everyFilterNarrows() throws Exception {
    final var repo = this.seedRepo(RepoType.NPM, uniqueRepoName("audit-flt"));
    this.insert(1, "alice", "repo.create", "Target-One", "SUCCESS", repo);
    this.insert(2, "bob", "auth.login", "session", "DENIED", null);
    this.insert(3, "carol", "user.delete", "dave", "SUCCESS", null);
    final var admin = this.adminBearerToken();

    assertThat(this.actorsOf(this.call(this.listMine(admin).param("action", "auth.login"))))
        .containsExactly("bob");
    assertThat(
            this.actorsOf(
                this.call(
                    this.listMine(admin)
                        .param("action", "auth.login")
                        .param("action", "repo.create"))))
        .containsExactly("bob", "alice");
    assertThat(
            this.actorsOf(
                this.call(
                    this.listMine(admin).param("actorName", this.prefix.toUpperCase() + "-CAROL"))))
        .containsExactly("carol");
    assertThat(this.actorsOf(this.call(this.listMine(admin).param("outcome", "DENIED"))))
        .containsExactly("bob");
    assertThat(this.actorsOf(this.call(this.listMine(admin).param("actorType", "SYSTEM"))))
        .isEmpty();
    assertThat(this.actorsOf(this.call(this.listMine(admin).param("repoName", repo.getName()))))
        .containsExactly("alice");
    assertThat(
            this.actorsOf(
                this.call(
                    this.listMine(admin)
                        .param("from", T0.plus(2, ChronoUnit.MINUTES).toString())
                        .param("to", T0.plus(3, ChronoUnit.MINUTES).toString()))))
        .containsExactly("bob");
  }

  @Test
  @DisplayName(
      "q matches the actor name or the target name, case-insensitive, with % taken literally")
  void queryMatchesActorOrTarget() throws Exception {
    this.insert(1, "alice", "repo.create", "Target-" + this.prefix + "-X", "SUCCESS", null);
    final var admin = this.adminBearerToken();

    final var byTarget =
        this.call(
            get(EVENTS).header(AUTHORIZATION, admin).param("q", "target-" + this.prefix + "-x"));
    final var literal =
        this.call(get(EVENTS).header(AUTHORIZATION, admin).param("q", this.prefix + "%"));

    assertThat(this.actorsOf(byTarget)).containsExactly("alice");
    assertThat(this.contentOf(literal)).isEmpty();
  }

  @Test
  @DisplayName("an unknown action, outcome or instant is a 400 validationError")
  void badFiltersAreRejected() throws Exception {
    final var admin = this.adminBearerToken();

    for (final var param : List.of("action", "outcome", "from")) {
      final var response = this.call(get(EVENTS).header(AUTHORIZATION, admin).param(param, "nope"));

      assertThat(response.getStatus()).as(param).isEqualTo(400);
      assertProblem(response.getContentAsString(), "validationError");
    }
  }

  @Test
  @DisplayName("pages are stable and sortable by actorName")
  void pagingAndSort() throws Exception {
    this.insert(1, "c", "auth.login");
    this.insert(2, "a", "auth.login");
    this.insert(3, "b", "auth.login");
    final var admin = this.adminBearerToken();

    final var first = this.call(this.listMine(admin).param("size", "2"));
    final var second = this.call(this.listMine(admin).param("size", "2").param("page", "1"));
    final var sorted = this.call(this.listMine(admin).param("sort", "actorName,asc"));

    assertThat(this.actorsOf(first)).containsExactly("b", "a");
    assertThat(this.actorsOf(second)).containsExactly("c");
    assertThat(this.actorsOf(sorted)).containsExactly("a", "b", "c");
  }

  @Test
  @DisplayName("the repository route lists only that repository's events, under any earlier name")
  void repoRouteListsOnlyItsRepo() throws Exception {
    final var repo = this.seedRepo(RepoType.NPM, uniqueRepoName("audit-own"));
    final var other = this.seedRepo(RepoType.NPM, uniqueRepoName("audit-other"));
    this.insert(1, "alice", "repo.create", "x", "SUCCESS", repo);
    this.insert(2, "bob", "repo.create", "y", "SUCCESS", other);
    this.newTransaction()
        .executeWithoutResult(
            _ ->
                this.jdbcTemplate.update(
                    "update audit_event set repo_name = 'old-name' where id = ?",
                    this.eventIds.getFirst()));
    final var path = "/api/repos/" + repo.getName() + "/audit-events";

    final var response =
        this.call(get(path).header(AUTHORIZATION, this.adminBearerToken()).param("q", this.prefix));
    final var forbidden = this.call(get(path).header(AUTHORIZATION, this.userBearerToken()));

    assertThat(this.actorsOf(response)).containsExactly("alice");
    assertThat(forbidden.getStatus()).isEqualTo(403);
  }

  private MockHttpServletResponse export(final MockHttpServletRequestBuilder request)
      throws Exception {
    final var started = this.perform(request).andReturn();
    if (!started.getRequest().isAsyncStarted()) {
      return started.getResponse();
    }
    return this.mockMvc.perform(asyncDispatch(started)).andReturn().getResponse();
  }

  @Test
  @DisplayName("the JSON export is the list for the same filters, as an attachment, not stored")
  void jsonExportMatchesTheList() throws Exception {
    this.insert(1, "alice", "repo.create");
    this.insert(2, "bob", "auth.login");
    this.insert(3, "carol", "auth.login");
    final var admin = this.adminBearerToken();

    final var list = this.contentOf(this.call(this.listMine(admin).param("action", "auth.login")));
    final var response =
        this.export(
            get(EXPORT)
                .header(AUTHORIZATION, admin)
                .param("format", "json")
                .param("q", this.prefix)
                .param("action", "auth.login"));
    final List<Map<String, Object>> exported =
        this.objectMapper.readValue(response.getContentAsString(), new TypeReference<>() {});

    assertThat(response.getStatus()).isEqualTo(200);
    assertThat(response.getContentType()).startsWith("application/json");
    assertThat(response.getHeader("Cache-Control")).isEqualTo("no-store");
    assertThat(response.getHeader("Content-Disposition"))
        .isEqualTo("attachment; filename=\"audit-events.json\"");
    assertThat(exported).isEqualTo(list);
  }

  @Test
  @DisplayName("the CSV export has a header row, one row per event and no formula cells")
  void csvExportIsSafe() throws Exception {
    final var repo = this.seedRepo(RepoType.NPM, uniqueRepoName("audit-csv"));
    this.insert(1, "alice", "repo.create", "=HYPERLINK(\"x\")", "SUCCESS", repo);
    this.insert(2, "bob", "auth.login");

    final var response =
        this.export(
            get("/api/repos/" + repo.getName() + "/audit-events/export")
                .header(AUTHORIZATION, this.adminBearerToken()));
    final var lines = response.getContentAsString(StandardCharsets.UTF_8).split("\r\n");

    assertThat(response.getStatus()).isEqualTo(200);
    assertThat(response.getContentType()).startsWith("text/csv");
    assertThat(response.getHeader("Content-Disposition"))
        .isEqualTo("attachment; filename=\"audit-events.csv\"");
    assertThat(lines).hasSize(2);
    assertThat(lines[0]).isEqualTo(String.join(",", AuditEventExportService.CSV_HEADER));
    assertThat(lines[1])
        .contains(this.prefix + "-alice")
        .contains("\"'=HYPERLINK(\"\"x\"\")\"")
        .contains(repo.getName());
  }

  @Test
  @DisplayName("an export of more events than the limit is refused with 400 exportTooLarge")
  void exportTooLarge() throws Exception {
    final var count = AuditEventExportService.MAX_EVENTS + 1;
    this.newTransaction()
        .executeWithoutResult(
            _ ->
                this.jdbcTemplate.update(
                    """
                    insert into audit_event (id, created_at, actor_type, actor_name, channel,
                      action, target_type, target_name, outcome)
                    select uuidv7(), ?, 'SYSTEM', ?, 'SCHEDULER', 'auth.login', 'session', 'x',
                      'SUCCESS'
                    from generate_series(1, ?)
                    """,
                    Timestamp.from(T0),
                    this.prefix + "-bulk",
                    count));

    try {
      final var response =
          this.export(
              get(EXPORT).header(AUTHORIZATION, this.adminBearerToken()).param("q", this.prefix));

      assertThat(response.getStatus()).isEqualTo(400);
      assertProblem(response.getContentAsString(), "exportTooLarge");
    } finally {
      this.newTransaction()
          .executeWithoutResult(
              _ ->
                  this.jdbcTemplate.update(
                      "delete from audit_event where actor_name = ?", this.prefix + "-bulk"));
    }
  }

  @Test
  @DisplayName("no route creates, changes or deletes an event")
  void eventsAreReadOnly() throws Exception {
    final var admin = this.adminBearerToken();
    final var id = this.insert(1, "alice", "auth.login");

    for (final var method : List.of("POST", "PUT", "PATCH", "DELETE")) {
      final var status =
          this.call(
                  request(HttpMethod.valueOf(method), EVENTS + "/" + id)
                      .header(AUTHORIZATION, admin))
              .getStatus();

      assertThat(status).as(method).isIn(404, 405);
    }
  }
}
