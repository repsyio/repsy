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
package io.repsy.os.server.protocols.maven.protocol;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.http.HttpHeaders.AUTHORIZATION;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

import io.repsy.os.AbstractIT;
import io.repsy.os.server.protocols.maven.shared.storage.services.MavenStorageService;
import io.repsy.os.server.protocols.shared.VersionPolicyFixtures;
import io.repsy.os.shared.repo.entities.Repo;
import io.repsy.os.shared.repo.services.RepoTxService;
import io.repsy.os.shared.usage.services.UsageUpdateService;
import io.repsy.os.shared.user.entities.User;
import io.repsy.os.shared.user.entities.UserRole;
import io.repsy.protocols.shared.repo.dtos.RepoType;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * RPS-2785: an artifact file of a new Maven version must follow the repo's version policy; a file
 * of a version the artifact already has is not checked, and a SNAPSHOT is judged by its declared
 * version.
 *
 * <p>Runs without a test transaction, like {@link MavenVersionTypeRedeployIT}: an accepted POM
 * registers its version in its own transaction, which cannot see an uncommitted repo row. It
 * deletes the repos and users it commits.
 */
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@DisplayName("Maven version policy (RPS-2785)")
class MavenVersionPolicyIT extends AbstractIT {

  @MockitoBean private UsageUpdateService usageUpdateService;

  @Autowired private RepoTxService repoTxService;
  @Autowired private MavenStorageService mavenStorageService;

  private final List<UUID> createdRepoIds = new ArrayList<>();
  private final List<UUID> createdUserIds = new ArrayList<>();

  @AfterEach
  void deleteCommittedData() {
    // Every table that references a repo cascades on delete, so this takes the artifacts with it.
    this.createdRepoIds.forEach(
        id -> this.jdbcTemplate.update("delete from repo where id = ?", id));
    this.createdRepoIds.clear();
    this.deleteCommittedUsers(this.createdUserIds);
    this.createdUserIds.clear();
  }

  private Repo mavenRepo() {
    final var name = uniqueRepoName("mvn-vp");
    final var created = this.repoTxService.createRepo(name, RepoType.MAVEN, false, null);
    this.createdRepoIds.add(created.getId());
    this.mavenStorageService.createRepo(created.getId());

    return this.repoRepository.findByName(name).orElseThrow();
  }

  private User admin() {
    final var userInfo =
        this.userTxService.create(uniqueUsername("mvn-admin"), UserRole.ADMIN, VALID_PASSWORD_HASH);
    this.createdUserIds.add(userInfo.getId());

    return this.userRepository.findById(userInfo.getId()).orElseThrow();
  }

  private ResultActions upload(
      final Repo repo, final User admin, final String path, final String body) throws Exception {
    return this.mockMvc.perform(
        put("/{repo}/{path}", repo.getName(), path)
            .header(AUTHORIZATION, this.protocolBearerTokenFor(admin))
            .contentType(MediaType.APPLICATION_XML)
            .content(body)
            .with(protocolPort()));
  }

  private int status(final Repo repo, final User admin, final String path, final String body)
      throws Exception {
    return this.upload(repo, admin, path, body).andReturn().getResponse().getStatus();
  }

  private static String pomPath(final String version) {
    return "com/acme/lib/%s/lib-%s.pom".formatted(version, version);
  }

  private static String pom(final String version) {
    return """
        <project>
          <modelVersion>4.0.0</modelVersion>
          <groupId>com.acme</groupId>
          <artifactId>lib</artifactId>
          <version>%s</version>
        </project>
        """
        .formatted(version);
  }

  private static void expectViolated(final ResultActions result) throws Exception {
    expectError(
        result,
        HttpStatus.FORBIDDEN,
        VersionPolicyFixtures.VIOLATED,
        VersionPolicyFixtures.VIOLATED,
        VersionPolicyFixtures.VIOLATED_TEXT);
  }

  @Test
  @DisplayName("a POM of a new version the policy refuses is a 403 and is not stored")
  void refusedVersionIsForbidden() throws Exception {
    final var repo = this.mavenRepo();
    final var admin = this.admin();
    VersionPolicyFixtures.setSemVer(this.jdbcTemplate, repo.getId());

    expectViolated(this.upload(repo, admin, pomPath("1.0"), pom("1.0")));
    expectViolated(this.upload(repo, admin, "com/acme/lib/1.0/lib-1.0.jar", "jar bytes"));

    assertThat(storageDirOf(repo).resolve(pomPath("1.0"))).doesNotExist();
    assertThat(storageDirOf(repo).resolve("com/acme/lib/1.0/lib-1.0.jar")).doesNotExist();
    assertThat(this.status(repo, admin, pomPath("1.0.0"), pom("1.0.0"))).isEqualTo(200);
    assertThat(storageDirOf(repo).resolve(pomPath("1.0.0"))).exists();
  }

  @Test
  @DisplayName("a SNAPSHOT is judged by its declared version")
  void snapshotIsJudgedByItsDeclaredVersion() throws Exception {
    final var repo = this.mavenRepo();
    final var admin = this.admin();
    VersionPolicyFixtures.setSemVer(this.jdbcTemplate, repo.getId());

    expectViolated(this.upload(repo, admin, pomPath("1.0-SNAPSHOT"), pom("1.0-SNAPSHOT")));
    assertThat(this.status(repo, admin, pomPath("1.0.0-SNAPSHOT"), pom("1.0.0-SNAPSHOT")))
        .isEqualTo(200);
    assertThat(
            this.status(
                repo,
                admin,
                "com/acme/lib/1.0.0-SNAPSHOT/lib-1.0.0-20260921.101010-1.jar",
                "jar bytes"))
        .isEqualTo(200);
  }

  @Test
  @DisplayName(
      "with no policy any version is stored, and a further file of it passes once one is set")
  void furtherFileOfAVersionRegisteredBeforeThePolicyIsNotChecked() throws Exception {
    final var repo = this.mavenRepo();
    final var admin = this.admin();
    assertThat(this.status(repo, admin, pomPath("1.0"), pom("1.0"))).isEqualTo(200);
    VersionPolicyFixtures.setSemVer(this.jdbcTemplate, repo.getId());

    final var sources = "com/acme/lib/1.0/lib-1.0-sources.jar";

    assertThat(this.status(repo, admin, sources, "sources bytes")).isEqualTo(200);
    assertThat(Files.readString(storageDirOf(repo).resolve(sources))).isEqualTo("sources bytes");
    expectViolated(this.upload(repo, admin, pomPath("1.1"), pom("1.1")));
  }
}
