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
package io.repsy.os.server.protocols.golang.protocol;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.http.HttpHeaders.AUTHORIZATION;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

import io.repsy.os.AbstractIT;
import io.repsy.os.server.protocols.shared.VersionPolicyFixtures;
import io.repsy.os.shared.repo.entities.Repo;
import io.repsy.protocols.shared.repo.dtos.RepoType;
import io.repsy.protocols.shared.repo.dtos.VersionPolicy;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletResponse;

/**
 * RPS-2785: a Go module upload (always a new version) must follow the repo's version policy. The
 * leading {@code v} of a Go version is not part of what the policy judges: {@code v1.2.3} is judged
 * as {@code 1.2.3}.
 */
@DisplayName("Go version policy (RPS-2785)")
class GolangVersionPolicyIT extends AbstractIT {

  private static final String MODULE = "example.com/policy";

  private Repo goRepo(final VersionPolicy policy, final String pattern) {
    final var repo = this.seedRepo(RepoType.GOLANG, uniqueRepoName("golang-vp"));
    VersionPolicyFixtures.setPolicy(this.jdbcTemplate, repo.getId(), policy, pattern);

    return this.reloadRepo(repo.getName());
  }

  private static byte[] moduleZip(final String version) {
    final var out = new ByteArrayOutputStream();

    try (final var zip = new ZipOutputStream(out)) {
      final var prefix = MODULE + "@" + version + "/";

      zip.putNextEntry(new ZipEntry(prefix + "go.mod"));
      zip.write(("module " + MODULE + "\n\ngo 1.21\n").getBytes(StandardCharsets.UTF_8));
      zip.closeEntry();
      zip.putNextEntry(new ZipEntry(prefix + "policy.go"));
      zip.write("package policy\n".getBytes(StandardCharsets.UTF_8));
      zip.closeEntry();
    } catch (final IOException e) {
      throw new UncheckedIOException(e);
    }

    return out.toByteArray();
  }

  private MockHttpServletResponse upload(final Repo repo, final String version) throws Exception {
    return this.mockMvc
        .perform(
            put("/{repo}/" + MODULE + "/@v/" + version, repo.getName())
                .header(AUTHORIZATION, this.adminProtocolBearerToken())
                .contentType("application/zip")
                .content(moduleZip(version))
                .with(protocolPort()))
        .andReturn()
        .getResponse();
  }

  private String versionList(final Repo repo) throws Exception {
    return this.mockMvc
        .perform(
            get("/{repo}/" + MODULE + "/@v/list", repo.getName())
                .header(AUTHORIZATION, this.adminProtocolBearerToken())
                .with(protocolPort()))
        .andReturn()
        .getResponse()
        .getContentAsString(StandardCharsets.UTF_8);
  }

  private int versionRows(final Repo repo) {
    this.entityManager.flush();

    return this.jdbcTemplate.queryForObject(
        """
        select count(*) from go_module_version v join go_module m on m.id = v.module_id
          where m.repo_id = ?""",
        Integer.class,
        repo.getId());
  }

  @Test
  @DisplayName("a version the policy refuses is a 403 versionPolicyViolated, nothing stored")
  void refusedVersionIsForbidden() throws Exception {
    final var repo = this.goRepo(VersionPolicy.REGEX, VersionPolicyFixtures.RELEASE_ONLY);

    final var refused = this.upload(repo, "v1.2.3-rc.1");

    final var body = refused.getContentAsString(StandardCharsets.UTF_8);
    assertThat(refused.getStatus()).as(body).isEqualTo(403);
    assertThat(body).contains("\"msgId\":\"%s\"".formatted(VersionPolicyFixtures.VIOLATED));
    assertThat(this.versionRows(repo)).isZero();
    assertThat(this.versionList(repo)).doesNotContain("v1.2.3-rc.1");
  }

  @Test
  @DisplayName("a SemVer policy judges v1.2.3 without its v and accepts it")
  void semVerPolicyAcceptsAGoVersionWithItsLeadingV() throws Exception {
    final var repo = this.goRepo(VersionPolicy.SEMVER, null);

    final var accepted = this.upload(repo, "v1.2.3");

    assertThat(accepted.getStatus())
        .as(accepted.getContentAsString(StandardCharsets.UTF_8))
        .isBetween(200, 299);
    assertThat(this.versionRows(repo)).isOne();
    assertThat(this.versionList(repo)).contains("v1.2.3");
  }
}
