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
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

import com.jayway.jsonpath.JsonPath;
import io.repsy.os.AbstractIT;
import io.repsy.os.server.protocols.npm.protocol.NpmPublishBodies;
import io.repsy.os.server.shared.token.entities.RepoDeployToken;
import io.repsy.os.server.shared.token.repositories.RepoDeployTokenRepository;
import io.repsy.os.server.shared.token.utils.TokenUsernameGenerator;
import io.repsy.os.shared.audit.services.ProtocolAuthFailureAuditService;
import io.repsy.os.shared.auth.utils.AuthUtils;
import io.repsy.os.shared.repo.entities.Repo;
import io.repsy.os.shared.repo.services.RepoTxService;
import io.repsy.os.shared.token.utils.TokenFactory;
import io.repsy.os.shared.usage.services.UsageUpdateService;
import io.repsy.protocols.shared.repo.dtos.RepoType;
import io.repsy.protocols.shared.token.DeployTokenHash;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.request.AbstractMockHttpServletRequestBuilder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

/**
 * The protocol events of the audit log (RPS-2847): a publish is one event per version whatever the
 * number of files, the caller is the credential the client used on the protocol channel, the
 * changes to an existing version are recorded, a delete is recorded from the panel and from the
 * protocol, and refused credentials are written as one aggregated event.
 */
@DisplayName("Audit log: protocol events")
class ProtocolAuditIT extends AbstractIT {

  private static final String SELECT_BY_REPO =
      """
      select "actor_type", "actor_name", "credential_name", "channel", "source_ip", "action",
        "target_type", "target_name", "repo_name", "outcome", "details"
      from "audit_event" where "repo_id" = ? order by "created_at", "action"
      """;
  private static final String GROUP_PATH = "com/example/audit/lib/1.0/";
  private static final String POM =
      """
      <project>
        <modelVersion>4.0.0</modelVersion>
        <groupId>com.example.audit</groupId>
        <artifactId>lib</artifactId>
        <version>1.0</version>
      </project>
      """;
  private static final String NPM_PACKAGE = "audit-package";
  private static final String PROTOCOL_LOGIN = "auth.protocol-login";

  @MockitoBean private UsageUpdateService usageUpdateService;

  @Autowired private ObjectMapper objectMapper;
  @Autowired private RepoDeployTokenRepository deployTokenRepository;
  @Autowired private ProtocolAuthFailureAuditService protocolAuthFailureAuditService;
  @Autowired private PlatformTransactionManager transactionManager;
  @Autowired private RepoTxService repoTxService;

  private final List<UUID> committedRepoIds = new ArrayList<>();

  @AfterEach
  void deleteCommittedEvents() {
    final var template = new TransactionTemplate(this.transactionManager);
    template.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    template.executeWithoutResult(
        _ ->
            this.committedRepoIds.forEach(
                id -> {
                  this.jdbcTemplate.update("delete from audit_event where repo_id = ?", id);
                  this.jdbcTemplate.update("delete from repo where id = ?", id);
                }));
  }

  /** The events of the repo, without the {@code repo.create} its seeding recorded. */
  private List<Map<String, Object>> eventsOf(final Repo repo) {
    if (this.entityManager.isJoinedToTransaction()) {
      this.entityManager.flush();
    }
    return this.jdbcTemplate.queryForList(SELECT_BY_REPO, repo.getId()).stream()
        .filter(event -> !"repo.create".equals(event.get("action")))
        .toList();
  }

  private List<Map<String, Object>> eventsOf(final Repo repo, final String action) {
    return this.eventsOf(repo).stream().filter(e -> action.equals(e.get("action"))).toList();
  }

  private MockHttpServletResponse protocol(final AbstractMockHttpServletRequestBuilder<?> request)
      throws Exception {
    return this.mockMvc
        .perform(request.with(protocolPort()).with(remoteAddr("198.51.100.7")))
        .andReturn()
        .getResponse();
  }

  /** Inserts a read-write deploy token for the repo and returns its secret. */
  private String seedDeployToken(final Repo repo, final String name) {
    final var secret = TokenFactory.deployToken();
    final var entity = new RepoDeployToken();

    entity.setRepo(this.repoRepository.getReferenceById(repo.getId()));
    entity.setName(name);
    entity.setUsername(TokenUsernameGenerator.deployTokenUsername());
    entity.setToken(DeployTokenHash.hash(secret));
    entity.setReadOnly(false);
    entity.setExpirationDate(Instant.now().plus(30, ChronoUnit.DAYS));
    entity.setTokenDurationDay(30);
    this.deployTokenRepository.save(entity);
    if (this.entityManager.isJoinedToTransaction()) {
      this.entityManager.flush();
    }

    return secret;
  }

  /** Creates a personal access token of the admin with every repo scope and returns its secret. */
  private String createAccessToken(final String name) throws Exception {
    final var response =
        this.perform(
                post("/api/profile/access-tokens")
                    .header(AUTHORIZATION, this.adminBearerToken())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(
                        "{\"name\":\"%s\",\"scopes\":[\"repo:read\",\"repo:write\",\"repo:manage\"]}"
                            .formatted(name)))
            .andReturn()
            .getResponse();

    assertThat(response.getStatus()).as(response.getContentAsString()).isEqualTo(201);

    return JsonPath.read(response.getContentAsString(), "$.token");
  }

  private MockHttpServletResponse putMaven(
      final Repo repo, final String file, final String body, final String authorization)
      throws Exception {
    return this.protocol(
        put("/{repo}/" + GROUP_PATH + file, repo.getName())
            .header(AUTHORIZATION, authorization)
            .content(body.getBytes(StandardCharsets.UTF_8)));
  }

  private void publishNpm(final Repo repo, final String version, final String authorization)
      throws Exception {
    final var response =
        this.protocol(
            put("/{repo}/{pkg}", repo.getName(), NPM_PACKAGE)
                .header(AUTHORIZATION, authorization)
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    NpmPublishBodies.body(
                        this.objectMapper, repo.getName(), NPM_PACKAGE, version, Map.of())));

    assertThat(response.getStatus()).as(response.getContentAsString()).isEqualTo(200);
  }

  /**
   * A Maven upload registers its rows in a transaction of its own, so the repo is committed (and
   * deleted again by {@link #deleteCommittedEvents}).
   */
  private Repo committedMavenRepo(final String prefix) {
    final var name = uniqueRepoName(prefix);
    final var template = new TransactionTemplate(this.transactionManager);
    template.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    template.executeWithoutResult(
        _ -> this.repoTxService.createRepo(name, RepoType.MAVEN, false, null));

    final var repo = this.repoRepository.findByName(name).orElseThrow();
    this.committedRepoIds.add(repo.getId());
    return repo;
  }

  @Test
  @Transactional(propagation = Propagation.NOT_SUPPORTED)
  @DisplayName(
      "a Maven deploy of one version with a deploy token is one publish event, whatever its files")
  void mavenDeployIsOneEvent() throws Exception {
    final var repo = this.committedMavenRepo("audit-mvn");
    final var credential = basicAuth("ci", this.seedDeployToken(repo, "ci-token"));

    for (final var file :
        List.of(
            "lib-1.0.pom",
            "lib-1.0.pom.sha1",
            "lib-1.0.jar",
            "lib-1.0.jar.sha1",
            "lib-1.0-sources.jar")) {
      final var body =
          file.endsWith(".pom") ? POM : file.endsWith(".sha1") ? "0".repeat(40) : "jar";
      final var response = this.putMaven(repo, file, body, credential);
      assertThat(response.getStatus())
          .as("%s: %s", file, response.getContentAsString())
          .isLessThan(300);
    }

    assertThat(this.eventsOf(repo))
        .singleElement()
        .satisfies(
            event -> {
              assertThat(event)
                  .containsEntry("action", "package.version.publish")
                  .containsEntry("actor_type", "DEPLOY_TOKEN")
                  .containsEntry("actor_name", "ci-token")
                  .containsEntry("credential_name", "ci-token")
                  .containsEntry("channel", "PROTOCOL")
                  .containsEntry("source_ip", "198.51.100.7")
                  .containsEntry("target_type", "package-version")
                  .containsEntry("target_name", "com.example.audit:lib@1.0")
                  .containsEntry("repo_name", repo.getName())
                  .containsEntry("outcome", "SUCCESS");
            });
  }

  @Test
  @Transactional(propagation = Propagation.NOT_SUPPORTED)
  @DisplayName("a refused Maven upload records nothing")
  void refusedUploadRecordsNothing() throws Exception {
    final var repo = this.committedMavenRepo("audit-mvn-bad");
    final var otherGroup = POM.replace("com.example.audit", "org.other");

    final var credential = basicAuth("ci", this.seedDeployToken(repo, "ci-token-bad"));

    final var response = this.putMaven(repo, "lib-1.0.pom", otherGroup, credential);

    assertThat(response.getStatus()).isEqualTo(400);
    assertThat(this.eventsOf(repo)).isEmpty();
  }

  @Test
  @DisplayName("an npm publish with an access token names the token and its user")
  void npmPublishWithAccessToken() throws Exception {
    final var repo = this.seedRepo(RepoType.NPM, uniqueRepoName("audit-npm"));
    final var secret = this.createAccessToken(uniqueUsername("audit-pat"));

    this.publishNpm(repo, "1.0.0", AuthUtils.AUTH_BEARER + secret);

    assertThat(this.eventsOf(repo, "package.version.publish"))
        .singleElement()
        .satisfies(
            event ->
                assertThat(event)
                    .containsEntry("actor_type", "ACCESS_TOKEN")
                    .containsEntry("channel", "PROTOCOL")
                    .containsEntry("target_name", NPM_PACKAGE + "@1.0.0"));
  }

  @Test
  @DisplayName("npm dist-tag add and remove, deprecate and unpublish are recorded")
  void npmChangesAreRecorded() throws Exception {
    final var repo = this.seedRepo(RepoType.NPM, uniqueRepoName("audit-npm-chg"));
    final var admin = this.adminProtocolBearerToken();
    this.publishNpm(repo, "1.0.0", admin);
    this.publishNpm(repo, "1.1.0", admin);

    final var tagPath = "/{repo}/-/package/" + NPM_PACKAGE + "/dist-tags/next";
    assertThat(
            this.protocol(
                    put(tagPath, repo.getName())
                        .header(AUTHORIZATION, admin)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("\"1.0.0\""))
                .getStatus())
        .isEqualTo(200);
    assertThat(
            this.protocol(delete(tagPath, repo.getName()).header(AUTHORIZATION, admin)).getStatus())
        .isEqualTo(200);
    this.deprecate(repo, admin);
    this.unpublish(repo, "1.0.0", admin);

    assertThat(this.eventsOf(repo, "npm.dist-tag.add"))
        .singleElement()
        .satisfies(
            event -> assertThat(String.valueOf(event.get("details"))).contains("\"tag\":\"next\""));
    assertThat(this.eventsOf(repo, "npm.dist-tag.remove")).hasSize(1);
    assertThat(this.eventsOf(repo, "package.version.deprecate"))
        .singleElement()
        .satisfies(event -> assertThat(event).containsEntry("target_name", NPM_PACKAGE + "@1.1.0"));
    assertThat(this.eventsOf(repo, "package.version.delete"))
        .singleElement()
        .satisfies(
            event ->
                assertThat(event)
                    .containsEntry("target_name", NPM_PACKAGE + "@1.0.0")
                    .containsEntry("channel", "PROTOCOL"));
  }

  private Map<String, Object> packument(final Repo repo, final String authorization)
      throws Exception {
    final var response =
        this.protocol(
            get("/{repo}/{pkg}", repo.getName(), NPM_PACKAGE)
                .queryParam("write", "true")
                .header(AUTHORIZATION, authorization));

    assertThat(response.getStatus()).isEqualTo(200);

    return this.objectMapper.readValue(
        response.getContentAsString(StandardCharsets.UTF_8), new TypeReference<>() {});
  }

  @SuppressWarnings("unchecked")
  private void deprecate(final Repo repo, final String authorization) throws Exception {
    final var packument = this.packument(repo, authorization);
    final var versions = (Map<String, Map<String, Object>>) packument.get("versions");
    versions.get("1.1.0").put("deprecated", "use 2.x");

    final var response =
        this.protocol(
            put("/{repo}/{pkg}", repo.getName(), NPM_PACKAGE)
                .header(AUTHORIZATION, authorization)
                .contentType(MediaType.APPLICATION_JSON)
                .content(this.objectMapper.writeValueAsBytes(packument)));

    assertThat(response.getStatus()).as(response.getContentAsString()).isEqualTo(200);
  }

  @SuppressWarnings("unchecked")
  private void unpublish(final Repo repo, final String version, final String authorization)
      throws Exception {
    final var packument = this.packument(repo, authorization);
    ((Map<String, Object>) packument.get("versions")).remove(version);
    final var distTags = (Map<String, Object>) packument.get("dist-tags");
    distTags.values().removeIf(version::equals);

    final var response =
        this.protocol(
            put("/{repo}/{pkg}/-rev/{rev}", repo.getName(), NPM_PACKAGE, "undefined")
                .header(AUTHORIZATION, authorization)
                .contentType(MediaType.APPLICATION_JSON)
                .content(this.objectMapper.writeValueAsBytes(packument)));

    assertThat(response.getStatus()).as(response.getContentAsString()).isEqualTo(200);
  }

  @Test
  @DisplayName("a version deleted in the panel is recorded on the panel channel")
  void panelDeleteIsRecorded() throws Exception {
    final var repo = this.seedRepo(RepoType.NPM, uniqueRepoName("audit-npm-del"));
    this.publishNpm(repo, "1.0.0", this.adminProtocolBearerToken());
    this.publishNpm(repo, "1.1.0", this.adminProtocolBearerToken());

    final var response =
        this.perform(
                delete(
                        "/api/npm/packages/{repo}/{pkg}/versions/{version}",
                        repo.getName(),
                        NPM_PACKAGE,
                        "1.0.0")
                    .header(AUTHORIZATION, this.adminBearerToken()))
            .andReturn()
            .getResponse();
    assertThat(response.getStatus()).as(response.getContentAsString()).isLessThan(300);

    assertThat(this.eventsOf(repo, "package.version.delete"))
        .singleElement()
        .satisfies(
            event ->
                assertThat(event)
                    .containsEntry("channel", "PANEL")
                    .containsEntry("actor_type", "USER")
                    .containsEntry("target_name", NPM_PACKAGE + "@1.0.0"));
  }

  @Test
  @DisplayName("a burst of refused protocol credentials from one address is one aggregated event")
  void refusedCredentialsAreAggregated() throws Exception {
    final var repo = this.seedRepo(RepoType.MAVEN, uniqueRepoName("audit-fail"), true, null);
    this.committedRepoIds.add(repo.getId());

    for (var i = 0; i < 3; i++) {
      final var response =
          this.mockMvc
              .perform(
                  get("/{repo}/" + GROUP_PATH + "lib-1.0.pom", repo.getName())
                      .header(AUTHORIZATION, basicAuth("nobody", "wrong-" + i))
                      .with(protocolPort())
                      .with(remoteAddr("198.51.100.99")))
              .andReturn()
              .getResponse();
      assertThat(response.getStatus()).isEqualTo(401);
    }

    this.protocolAuthFailureAuditService.flushAll();

    assertThat(this.eventsOf(repo, PROTOCOL_LOGIN))
        .singleElement()
        .satisfies(
            event -> {
              assertThat(event)
                  .containsEntry("outcome", "FAILED")
                  .containsEntry("actor_type", "ANONYMOUS")
                  .containsEntry("channel", "PROTOCOL")
                  .containsEntry("source_ip", "198.51.100.99")
                  .containsEntry("target_type", "repo");
              assertThat(String.valueOf(event.get("details"))).contains("\"count\":3");
            });
  }
}
