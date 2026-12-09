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
import static org.springframework.http.HttpHeaders.USER_AGENT;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.repsy.os.AbstractIT;
import io.repsy.os.shared.audit.services.AuditPurgeService;
import io.repsy.os.shared.repo.services.RepoTxService;
import io.repsy.os.shared.user.entities.UserRole;
import io.repsy.protocols.shared.repo.dtos.RepoType;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The audit log end to end (RPS-2846): what a panel change and a sign-in record, that a rolled back
 * change records nothing, and that the purge deletes expired events in batches that skip a locked
 * row. A refused sign-in and the purge commit on purpose; every row this class writes is deleted
 * again by its target name.
 */
@DisplayName("Audit log")
class AuditEventIT extends AbstractIT {

  private static final String SELECT_BY_TARGET =
      """
      select "actor_type", "actor_id", "actor_name", "channel", "source_ip", "user_agent", "action",
             "target_type", "target_name", "repo_id", "repo_name", "outcome", "details"
      from "audit_event" where "target_name" = ? order by "created_at"
      """;

  @Autowired private PlatformTransactionManager transactionManager;
  @Autowired private RepoTxService repoTxService;
  @Autowired private AuditPurgeService auditPurgeService;

  private final List<String> targetNames = new ArrayList<>();

  private TransactionTemplate newTransaction() {
    final var template = new TransactionTemplate(this.transactionManager);
    template.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    return template;
  }

  @AfterEach
  void deleteOwnRows() {
    this.newTransaction()
        .executeWithoutResult(
            _ ->
                this.targetNames.forEach(
                    name ->
                        this.jdbcTemplate.update(
                            "delete from \"audit_event\" where \"target_name\" = ?", name)));
  }

  private List<Map<String, Object>> eventsOf(final String targetName) {
    if (this.entityManager.isJoinedToTransaction()) {
      // The events are JPA entities; push them to the database before reading it with JDBC.
      this.entityManager.flush();
    }
    return this.jdbcTemplate.queryForList(SELECT_BY_TARGET, targetName);
  }

  private String target(final String name) {
    this.targetNames.add(name);
    return name;
  }

  @Test
  @DisplayName("a sign-in records the user, the panel channel, the address and the user agent")
  void loginIsRecorded() throws Exception {
    final var user = this.createUser(this.target(uniqueUsername("audit")), UserRole.USER);

    this.perform(
            post("/api/auth/login")
                .with(remoteAddr("203.0.113.10"))
                .header(USER_AGENT, "repsy-it/1.0")
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    "{\"username\":\"%s\",\"password\":\"%s\"}"
                        .formatted(user.getUsername(), VALID_PASSWORD)))
        .andExpect(status().isOk());

    assertThat(this.eventsOf(user.getUsername()))
        .singleElement()
        .satisfies(
            event -> {
              assertThat(event)
                  .containsEntry("action", "auth.login")
                  .containsEntry("actor_type", "USER")
                  .containsEntry("actor_id", user.getId())
                  .containsEntry("actor_name", user.getUsername())
                  .containsEntry("channel", "PANEL")
                  .containsEntry("source_ip", "203.0.113.10")
                  .containsEntry("user_agent", "repsy-it/1.0")
                  .containsEntry("target_type", "session")
                  .containsEntry("outcome", "SUCCESS");
            });
  }

  @Test
  @DisplayName("a refused sign-in is recorded, and outlives the rollback of the request")
  void refusedLoginIsRecorded() throws Exception {
    final var username = this.target(uniqueUsername("nobody"));

    this.perform(
            post("/api/auth/login")
                .with(remoteAddr("203.0.113.11"))
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    "{\"username\":\"%s\",\"password\":\"%s\"}".formatted(username, "Wrong1!pass")))
        .andExpect(status().isUnauthorized());

    final var committed = this.newTransaction().execute(_ -> this.eventsOf(username));

    assertThat(committed)
        .singleElement()
        .satisfies(
            event ->
                assertThat(event)
                    .containsEntry("action", "auth.login")
                    .containsEntry("outcome", "FAILED")
                    .containsEntry("actor_name", username)
                    .containsEntry("source_ip", "203.0.113.11")
                    .containsEntry("details", "{\"reason\":\"invalidCredentials\"}"));
  }

  @Test
  @DisplayName("creating a repo records the repo, its type and the admin who created it")
  void repoCreateIsRecorded() throws Exception {
    final var name = this.target(uniqueRepoName("audit"));

    this.perform(
            post("/api/repos")
                .header(AUTHORIZATION, this.adminBearerToken())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"%s\",\"type\":\"MAVEN\"}".formatted(name)))
        .andExpect(status().isCreated());

    final var repoId = this.reloadRepo(name).getId();

    assertThat(this.eventsOf(name))
        .singleElement()
        .satisfies(
            event -> {
              assertThat(event)
                  .containsEntry("action", "repo.create")
                  .containsEntry("actor_type", "USER")
                  .containsEntry("channel", "PANEL")
                  .containsEntry("target_type", "repo")
                  .containsEntry("repo_id", repoId)
                  .containsEntry("repo_name", name);
              assertThat(String.valueOf(event.get("details"))).contains("\"repoType\":\"MAVEN\"");
            });
  }

  @Test
  @Transactional(propagation = Propagation.NOT_SUPPORTED)
  @DisplayName("a change that is rolled back leaves no event")
  void rolledBackChangeRecordsNothing() {
    final var name = this.target(uniqueRepoName("rollback"));

    this.newTransaction()
        .executeWithoutResult(
            status -> {
              this.repoTxService.createRepo(name, RepoType.NPM, false, null);
              status.setRollbackOnly();
            });

    assertThat(this.eventsOf(name)).isEmpty();
    assertThat(this.repoRepository.findByName(name)).isEmpty();
  }

  @Test
  @Transactional(propagation = Propagation.NOT_SUPPORTED)
  @DisplayName("the purge deletes expired events and skips one another transaction holds")
  void purgeSkipsLockedRows() throws Exception {
    final var expired = this.target("purge-" + randomTag());
    final var fresh = this.target("purge-" + randomTag());
    final var old = Instant.now().minus(400, ChronoUnit.DAYS);

    for (var i = 0; i < 3; i++) {
      this.insertEvent(expired, old.plusSeconds(i));
    }
    this.insertEvent(fresh, Instant.now());

    final var locked = new CountDownLatch(1);
    final var release = new CountDownLatch(1);

    try (var executor = Executors.newSingleThreadExecutor()) {
      final var holder =
          executor.submit(
              () ->
                  this.newTransaction()
                      .executeWithoutResult(
                          _ -> {
                            this.jdbcTemplate.queryForList(
                                "select \"id\" from \"audit_event\" where \"target_name\" = ?"
                                    + " order by \"created_at\" limit 1 for update",
                                expired);
                            locked.countDown();
                            await(release);
                          }));

      assertThat(locked.await(10, TimeUnit.SECONDS)).isTrue();

      this.auditPurgeService.purgeExpired();
      assertThat(this.eventsOf(expired)).as("the locked row survives").hasSize(1);

      release.countDown();
      holder.get(10, TimeUnit.SECONDS);
    }

    this.auditPurgeService.purgeExpired();

    assertThat(this.eventsOf(expired)).isEmpty();
    assertThat(this.eventsOf(fresh)).as("a fresh event is kept").hasSize(1);
  }

  private void insertEvent(final String targetName, final Instant createdAt) {
    this.jdbcTemplate.update(
        """
        insert into "audit_event" ("id", "created_at", "actor_type", "actor_name", "channel",
          "action", "target_type", "target_name", "outcome")
        values (?, ?, 'SYSTEM', 'system', 'SCHEDULER', 'repo.update', 'repo', ?, 'SUCCESS')
        """,
        UUID.randomUUID(),
        Timestamp.from(createdAt),
        targetName);
  }

  private static void await(final CountDownLatch latch) {
    try {
      latch.await(10, TimeUnit.SECONDS);
    } catch (final InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }
}
