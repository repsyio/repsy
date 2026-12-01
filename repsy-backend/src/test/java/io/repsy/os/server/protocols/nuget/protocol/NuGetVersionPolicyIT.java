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
package io.repsy.os.server.protocols.nuget.protocol;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.http.HttpHeaders.AUTHORIZATION;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;

import io.repsy.os.AbstractIT;
import io.repsy.os.server.protocols.nuget.shared.storage.NuGetStorageService;
import io.repsy.os.server.protocols.shared.VersionPolicyFixtures;
import io.repsy.os.shared.repo.entities.Repo;
import io.repsy.os.shared.repo.services.RepoTxService;
import io.repsy.os.shared.usage.services.UsageUpdateService;
import io.repsy.protocols.shared.repo.dtos.RepoType;
import io.repsy.protocols.shared.repo.dtos.VersionPolicy;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpMethod;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockPart;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * RPS-2785: a NuGet push of a new version must follow the repo's version policy; a re-push of a
 * stored version is not checked.
 *
 * <p>The repo is committed first, like in {@link NuGetPublishProtocolIT}: the package row is
 * inserted in a {@code REQUIRES_NEW} transaction that cannot see an uncommitted repo. {@link
 * UsageUpdateService} is mocked: it is {@code @Async}.
 */
@DisplayName("NuGet version policy (RPS-2785)")
class NuGetVersionPolicyIT extends AbstractIT {

  private static final String PUSH_PATH = "/{repo}/v3/package";
  private static final List<UUID> COMMITTED_REPOS = new CopyOnWriteArrayList<>();

  @MockitoBean private UsageUpdateService usageUpdateService;

  @Autowired private RepoTxService repoTxService;
  @Autowired private NuGetStorageService nugetStorageService;
  @Autowired private PlatformTransactionManager transactionManager;

  @AfterAll
  static void deleteCommittedRepos(@Autowired final JdbcTemplate jdbcTemplate) {
    // Every table that references a repo cascades on delete, so this takes the packages with it.
    COMMITTED_REPOS.forEach(id -> jdbcTemplate.update("delete from repo where id = ?", id));
    COMMITTED_REPOS.clear();
  }

  private Repo committedRepo(final VersionPolicy policy) {
    final var name = uniqueRepoName("nuget-vp");
    final var template = new TransactionTemplate(this.transactionManager);
    template.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);

    final var created =
        template.execute(
            _ -> {
              final var repo = this.repoTxService.createRepo(name, RepoType.NUGET, false, null);
              this.nugetStorageService.createRepo(repo.getId());
              VersionPolicyFixtures.setPolicy(this.jdbcTemplate, repo.getId(), policy, null);
              return repo;
            });
    COMMITTED_REPOS.add(Objects.requireNonNull(created).getId());

    return this.reloadRepo(name);
  }

  private static byte[] nupkg(final String id, final String version, final String marker) {
    final var nuspec =
        """
        <?xml version="1.0" encoding="utf-8"?>
        <package xmlns="http://schemas.microsoft.com/packaging/2013/05/nuspec.xsd">
          <metadata>
            <id>%s</id>
            <version>%s</version>
            <authors>Repsy</authors>
            <description>version policy fixture %s</description>
          </metadata>
        </package>
        """
            .formatted(id, version, marker);
    final var out = new ByteArrayOutputStream();

    try (final var zip = new ZipOutputStream(out)) {
      add(zip, "[Content_Types].xml", "<Types/>");
      add(zip, "_rels/.rels", "<Relationships/>");
      add(zip, id + ".nuspec", nuspec);
      add(zip, "lib/net8.0/" + id + ".dll", "MZ fixture assembly " + marker);
    } catch (final IOException e) {
      throw new UncheckedIOException(e);
    }

    return out.toByteArray();
  }

  private static void add(final ZipOutputStream zip, final String name, final String content)
      throws IOException {
    zip.putNextEntry(FixtureZipEntry.named(name));
    zip.write(content.getBytes(StandardCharsets.UTF_8));
    zip.closeEntry();
  }

  private MockHttpServletResponse push(final Repo repo, final byte[] nupkg) throws Exception {
    return this.mockMvc
        .perform(
            multipart(HttpMethod.PUT, PUSH_PATH, repo.getName())
                .part(new MockPart("package", "package.nupkg", nupkg))
                .header(AUTHORIZATION, this.adminProtocolBearerToken())
                .with(protocolPort()))
        .andReturn()
        .getResponse();
  }

  private String versionIndex(final Repo repo, final String id) throws Exception {
    return this.mockMvc
        .perform(
            get("/{repo}/v3/package/{id}/index.json", repo.getName(), id.toLowerCase(Locale.ROOT))
                .with(protocolPort()))
        .andReturn()
        .getResponse()
        .getContentAsString(StandardCharsets.UTF_8);
  }

  private int storedVersions(final Repo repo, final String version) {
    this.entityManager.flush();

    return this.jdbcTemplate.queryForObject(
        """
        select count(*) from nuget_package_version v join nuget_package p on p.id = v.package_id
          where p.repo_id = ? and v.version = ?""",
        Integer.class,
        repo.getId(),
        version);
  }

  private static String packageId() {
    return "Repsy.Policy" + randomTag();
  }

  @Test
  @DisplayName("a new version the policy refuses is a 403 versionPolicyViolated, nothing stored")
  void refusedVersionIsForbidden() throws Exception {
    final var repo = this.committedRepo(VersionPolicy.SEMVER);
    final var id = packageId();

    final var refused = this.push(repo, nupkg(id, "1.0.0.1", "four parts"));

    final var body = refused.getContentAsString(StandardCharsets.UTF_8);
    assertThat(refused.getStatus()).as(body).isEqualTo(403);
    assertThat(body).contains(VersionPolicyFixtures.VIOLATED);
    assertThat(this.storedVersions(repo, "1.0.0.1")).isZero();
    assertThat(this.versionIndex(repo, id)).doesNotContain("1.0.0.1");
  }

  @Test
  @DisplayName("a new version the policy accepts is stored")
  void acceptedVersionIsStored() throws Exception {
    final var repo = this.committedRepo(VersionPolicy.SEMVER);
    final var id = packageId();

    final var accepted = this.push(repo, nupkg(id, "1.0.0", "release"));

    assertThat(accepted.getStatus())
        .as(accepted.getContentAsString(StandardCharsets.UTF_8))
        .isEqualTo(201);
    assertThat(this.storedVersions(repo, "1.0.0")).isOne();
  }

  @Test
  @DisplayName("re-pushing a version stored before the policy is not checked")
  void rePushOfAnExistingVersionIsNotChecked() throws Exception {
    final var repo = this.committedRepo(VersionPolicy.NONE);
    final var id = packageId();
    final var first = this.push(repo, nupkg(id, "1.0.0.1", "original"));
    assertThat(first.getStatus())
        .as(first.getContentAsString(StandardCharsets.UTF_8))
        .isEqualTo(201);
    VersionPolicyFixtures.setSemVer(this.jdbcTemplate, repo.getId());
    final var enforced = this.reloadRepo(repo.getName());

    final var again = this.push(enforced, nupkg(id, "1.0.0.1", "replaced"));

    assertThat(again.getStatus())
        .as(again.getContentAsString(StandardCharsets.UTF_8))
        .isEqualTo(201);
    assertThat(this.storedVersions(enforced, "1.0.0.1")).isOne();
  }
}
