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

import io.repsy.os.AbstractIT;
import io.repsy.os.server.protocols.shared.VersionPolicyFixtures;
import io.repsy.os.shared.repo.entities.Repo;
import io.repsy.os.shared.usage.services.UsageUpdateService;
import io.repsy.protocols.shared.repo.dtos.RepoType;
import io.repsy.protocols.shared.repo.dtos.VersionPolicy;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import tools.jackson.databind.ObjectMapper;

/**
 * RPS-2785: an npm publish of a new version must follow the repo's version policy; republishing a
 * stored version is not checked. npm only takes SemVer, so a {@code REGEX} policy that refuses a
 * pre-release is used.
 *
 * <p>{@link UsageUpdateService} is mocked: it is {@code @Async} and cannot see this class's
 * uncommitted rows.
 */
@DisplayName("npm version policy (RPS-2785)")
class NpmVersionPolicyIT extends AbstractIT {

  private static final String PACKAGE = "policy-demo";

  @MockitoBean private UsageUpdateService usageUpdateService;

  @Autowired private ObjectMapper objectMapper;

  private Repo npmRepo() {
    return this.seedRepo(RepoType.NPM, uniqueRepoName("npm-vp"));
  }

  private Repo releaseOnly(final Repo repo) {
    VersionPolicyFixtures.setPolicy(
        this.jdbcTemplate, repo.getId(), VersionPolicy.REGEX, VersionPolicyFixtures.RELEASE_ONLY);

    return this.reloadRepo(repo.getName());
  }

  private MockHttpServletResponse publish(
      final Repo repo, final String version, final String tarball) throws Exception {
    final var body =
        NpmPublishBodies.body(
            this.objectMapper,
            repo.getName(),
            PACKAGE,
            version,
            Map.of(),
            tarball.getBytes(StandardCharsets.UTF_8));

    return this.mockMvc
        .perform(
            put("/{repo}/{pkg}", repo.getName(), PACKAGE)
                .header(AUTHORIZATION, this.adminProtocolBearerToken())
                .contentType(MediaType.APPLICATION_JSON)
                .content(body)
                .with(protocolPort()))
        .andReturn()
        .getResponse();
  }

  private MockHttpServletResponse read(final Repo repo, final String path) throws Exception {
    return this.mockMvc
        .perform(
            get("/{repo}/" + path, repo.getName())
                .header(AUTHORIZATION, this.adminProtocolBearerToken())
                .with(protocolPort()))
        .andReturn()
        .getResponse();
  }

  @Test
  @DisplayName("a new version the policy refuses is a 403 versionPolicyViolated, nothing stored")
  void refusedVersionIsForbidden() throws Exception {
    final var repo = this.releaseOnly(this.npmRepo());

    final var refused = this.publish(repo, "1.2.3-rc.1", "rc");

    assertThat(refused.getStatus()).as(refused.getContentAsString()).isEqualTo(403);
    assertThat(refused.getContentAsString())
        .contains("\"msgId\":\"%s\"".formatted(VersionPolicyFixtures.VIOLATED));
    assertThat(this.read(repo, PACKAGE).getStatus()).isEqualTo(404);
    assertThat(this.read(repo, PACKAGE + "/-/" + PACKAGE + "-1.2.3-rc.1.tgz").getStatus())
        .isEqualTo(404);
  }

  @Test
  @DisplayName("a new version the policy accepts is published")
  void acceptedVersionIsPublished() throws Exception {
    final var repo = this.releaseOnly(this.npmRepo());

    final var accepted = this.publish(repo, "1.2.3", "release");

    assertThat(accepted.getStatus()).as(accepted.getContentAsString()).isEqualTo(200);
    assertThat(this.read(repo, PACKAGE).getContentAsString()).contains("1.2.3");
  }

  @Test
  @DisplayName("republishing a version stored before the policy is not checked")
  void republishOfAnExistingVersionIsNotChecked() throws Exception {
    final var repo = this.npmRepo();
    final var first = this.publish(repo, "1.2.3-rc.1", "original");
    assertThat(first.getStatus()).as(first.getContentAsString()).isEqualTo(200);
    final var enforced = this.releaseOnly(repo);

    final var again = this.publish(enforced, "1.2.3-rc.1", "replacement");

    assertThat(again.getStatus()).as(again.getContentAsString()).isEqualTo(200);
    assertThat(
            this.read(enforced, PACKAGE + "/-/" + PACKAGE + "-1.2.3-rc.1.tgz").getContentAsString())
        .isEqualTo("replacement");
  }
}
