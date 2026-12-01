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
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import io.repsy.os.AbstractIT;
import io.repsy.os.server.protocols.shared.VersionPolicyFixtures;
import io.repsy.os.shared.repo.entities.Repo;
import io.repsy.os.shared.usage.services.UsageUpdateService;
import io.repsy.protocols.shared.repo.dtos.RepoType;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockPart;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

/**
 * RPS-2785: a twine upload of a new release must follow the repo's version policy; another file of
 * a release the package already has is not checked.
 *
 * <p>{@link UsageUpdateService} is mocked: it is {@code @Async} and cannot see this class's
 * uncommitted rows.
 */
@DisplayName("PyPI version policy (RPS-2785)")
class PypiVersionPolicyIT extends AbstractIT {

  private static final String PACKAGE = "policy-demo";

  @MockitoBean private UsageUpdateService usageUpdateService;

  private Repo pypiRepo() {
    return this.seedRepo(RepoType.PYPI, uniqueRepoName("pypi-vp"));
  }

  private Repo withSemVer(final Repo repo) {
    VersionPolicyFixtures.setSemVer(this.jdbcTemplate, repo.getId());

    return this.reloadRepo(repo.getName());
  }

  private static String sha256Hex(final byte[] bytes) throws Exception {
    return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
  }

  // Posted as a plain multipart/form-data request with the file as a part, like
  // PypiUploadRequestRulesIT, so DispatcherServlet resolves it the way it does on the wire.
  private static RequestPostProcessor part(final MockPart part) {
    return request -> {
      request.addPart(part);
      return request;
    };
  }

  private MockHttpServletResponse upload(
      final Repo repo, final String version, final String filename) throws Exception {
    final var content = ("bytes of " + filename).getBytes(StandardCharsets.UTF_8);

    return this.mockMvc
        .perform(
            post("/{repo}/", repo.getName())
                .contentType(MediaType.MULTIPART_FORM_DATA)
                .with(part(new MockPart("content", filename, content)))
                .param(":action", "file_upload")
                .param("name", PACKAGE)
                .param("version", version)
                .param("requires_python", ">=3.9")
                .param("sha256_digest", sha256Hex(content))
                .header(AUTHORIZATION, this.adminProtocolBearerToken())
                .with(protocolPort()))
        .andReturn()
        .getResponse();
  }

  private List<String> storedReleases(final Repo repo) {
    this.entityManager.flush();

    return this.jdbcTemplate.queryForList(
        """
        select r.version from pypi_release r join pypi_package p on p.id = r.package_id
        where p.repo_id = ?""",
        String.class,
        repo.getId());
  }

  @Test
  @DisplayName("a new release the policy refuses is a 403 versionPolicyViolated, nothing stored")
  void refusedReleaseIsForbidden() throws Exception {
    final var repo = this.withSemVer(this.pypiRepo());

    final var refused = this.upload(repo, "1.0", "policy_demo-1.0-py3-none-any.whl");

    assertThat(refused.getStatus()).as(refused.getContentAsString()).isEqualTo(403);
    assertThat(refused.getContentAsString())
        .contains("\"msgId\":\"%s\"".formatted(VersionPolicyFixtures.VIOLATED));
    assertThat(this.storedReleases(repo)).isEmpty();
  }

  @Test
  @DisplayName("a new release the policy accepts is stored")
  void acceptedReleaseIsStored() throws Exception {
    final var repo = this.withSemVer(this.pypiRepo());

    final var accepted = this.upload(repo, "1.0.0", "policy_demo-1.0.0-py3-none-any.whl");

    assertThat(accepted.getStatus()).as(accepted.getContentAsString()).isEqualTo(200);
    assertThat(this.storedReleases(repo)).containsExactly("1.0.0");
  }

  @Test
  @DisplayName("another file of a release stored before the policy is not checked")
  void anotherFileOfAnExistingReleaseIsNotChecked() throws Exception {
    final var repo = this.pypiRepo();
    final var first = this.upload(repo, "1.0", "policy_demo-1.0-py3-none-any.whl");
    assertThat(first.getStatus()).as(first.getContentAsString()).isEqualTo(200);
    final var enforced = this.withSemVer(repo);

    final var sdist = this.upload(enforced, "1.0", "policy_demo-1.0.tar.gz");

    assertThat(sdist.getStatus()).as(sdist.getContentAsString()).isEqualTo(200);
    assertThat(this.storedReleases(enforced)).containsExactly("1.0");
    assertThat(this.upload(enforced, "1.1", "policy_demo-1.1.tar.gz").getStatus()).isEqualTo(403);
  }
}
