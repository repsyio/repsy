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

import io.repsy.os.AbstractIT;
import io.repsy.os.server.protocols.ruby.shared.storage.services.RubyStorageService;
import io.repsy.os.server.protocols.shared.VersionPolicyFixtures;
import io.repsy.os.shared.repo.entities.Repo;
import io.repsy.os.shared.repo.services.RepoTxService;
import io.repsy.os.shared.usage.services.UsageUpdateService;
import io.repsy.protocols.shared.repo.dtos.RepoType;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * RPS-2785: a {@code gem push} of a new version must follow the repo's version policy; a push that
 * replaces a stored version is not checked.
 *
 * <p>{@link UsageUpdateService} is mocked: it is {@code @Async} and cannot see this class's
 * uncommitted rows.
 */
@DisplayName("Ruby version policy (RPS-2785)")
class RubyVersionPolicyIT extends AbstractIT {

  private static final String GEM = "policy-gem";

  @MockitoBean private UsageUpdateService usageUpdateService;

  @Autowired private RepoTxService repoTxService;
  @Autowired private RubyStorageService rubyStorageService;

  private Repo rubyRepo() {
    return this.seedRepo(RepoType.RUBY, uniqueRepoName("ruby-vp"));
  }

  private Repo withSemVer(final Repo repo) {
    VersionPolicyFixtures.setSemVer(this.jdbcTemplate, repo.getId());

    return this.reloadRepo(repo.getName());
  }

  private MockHttpServletResponse push(final Repo repo, final byte[] gem) throws Exception {
    return this.push(repo, gem, this.adminProtocolBearerToken());
  }

  private MockHttpServletResponse push(final Repo repo, final byte[] gem, final String token)
      throws Exception {
    return this.mockMvc
        .perform(
            post(PUBLISH_PATH, repo.getName())
                .header(AUTHORIZATION, token)
                .contentType(MediaType.APPLICATION_OCTET_STREAM)
                .content(gem)
                .with(protocolPort()))
        .andReturn()
        .getResponse();
  }

  private int downloadStatus(final Repo repo, final String version) throws Exception {
    return this.downloadStatus(repo, version, this.adminProtocolBearerToken());
  }

  private int downloadStatus(final Repo repo, final String version, final String token)
      throws Exception {
    return this.mockMvc
        .perform(
            get("/{repo}/gems/{file}", repo.getName(), GEM + "-" + version + ".gem")
                .header(AUTHORIZATION, token)
                .with(protocolPort()))
        .andReturn()
        .getResponse()
        .getStatus();
  }

  private int storedVersions(final Repo repo, final String version) {
    if (TransactionSynchronizationManager.isActualTransactionActive()) {
      this.entityManager.flush();
    }

    return this.jdbcTemplate.queryForObject(
        """
        select count(*) from ruby_gem_version v join ruby_gem g on g.id = v.gem_id
          where g.repo_id = ? and v.version = ?""",
        Integer.class,
        repo.getId(),
        version);
  }

  /**
   * Runs without a test transaction: the refused push rolls back its own row, which a test
   * transaction would keep visible. Deletes the repo it commits.
   */
  @Test
  @Transactional(propagation = Propagation.NOT_SUPPORTED)
  @DisplayName("a new version the policy refuses is a 403 versionPolicyViolated, nothing stored")
  void refusedVersionIsForbidden() throws Exception {
    final var name = uniqueRepoName("ruby-vp");
    final var created = this.repoTxService.createRepo(name, RepoType.RUBY, false, null);

    try {
      this.rubyStorageService.createRepo(created.getId());
      VersionPolicyFixtures.setSemVer(this.jdbcTemplate, created.getId());
      final var repo = this.repoRepository.findByName(name).orElseThrow();
      // The seeded admin: creating a user needs a transaction.
      final var token = this.protocolBearerTokenFor(this.seededAdmin());

      final var refused = this.push(repo, gem(GEM, "1.0"), token);

      final var body = refused.getContentAsString(StandardCharsets.UTF_8);
      assertThat(refused.getStatus()).as(body).isEqualTo(403);
      assertThat(body).contains(VersionPolicyFixtures.VIOLATED);
      assertThat(this.storedVersions(repo, "1.0")).isZero();
      assertThat(this.downloadStatus(repo, "1.0", token)).isEqualTo(404);
    } finally {
      // Every table that references a repo cascades on delete, so this takes the gems with it.
      this.jdbcTemplate.update("delete from repo where id = ?", created.getId());
    }
  }

  @Test
  @DisplayName("a new version the policy accepts is stored")
  void acceptedVersionIsStored() throws Exception {
    final var repo = this.withSemVer(this.rubyRepo());

    final var accepted = this.push(repo, gem(GEM, "1.0.0"));

    assertThat(accepted.getStatus())
        .as(accepted.getContentAsString(StandardCharsets.UTF_8))
        .isEqualTo(200);
    assertThat(this.downloadStatus(repo, "1.0.0")).isEqualTo(200);
  }

  @Test
  @DisplayName("re-pushing a version stored before the policy is not checked")
  void rePushOfAnExistingVersionIsNotChecked() throws Exception {
    final var repo = this.rubyRepo();
    assertThat(this.push(repo, gem(GEM, "1.0")).getStatus()).isEqualTo(200);
    final var enforced = this.withSemVer(repo);

    final var again = this.push(enforced, gem(GEM, "1.0", "ruby", "replaced"));

    assertThat(again.getStatus())
        .as(again.getContentAsString(StandardCharsets.UTF_8))
        .isEqualTo(200);
    assertThat(this.storedVersions(enforced, "1.0")).isOne();
  }
}
