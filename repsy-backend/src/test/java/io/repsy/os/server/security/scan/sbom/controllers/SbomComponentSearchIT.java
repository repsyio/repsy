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
package io.repsy.os.server.security.scan.sbom.controllers;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.http.HttpHeaders.AUTHORIZATION;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

import com.jayway.jsonpath.JsonPath;
import io.repsy.core.events.ArtifactVersionDeletedEvent;
import io.repsy.libs.scanner.dtos.SbomInfo;
import io.repsy.libs.scanner.dtos.Severity;
import io.repsy.os.server.security.scan.dtos.ScanStatus;
import io.repsy.os.server.security.scan.entities.VulnerabilityScan;
import io.repsy.os.server.security.scan.repositories.VulnerabilityScanRepository;
import io.repsy.os.server.security.scan.sbom.dtos.SbomTarget;
import io.repsy.os.server.security.scan.sbom.services.ArtifactSbomService;
import io.repsy.os.server.shared.auth.AbstractPatIT;
import io.repsy.os.shared.repo.entities.Repo;
import io.repsy.os.shared.token.dtos.TokenScope;
import io.repsy.os.shared.user.entities.UserRole;
import io.repsy.protocols.shared.repo.dtos.RepoType;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.result.MockMvcResultMatchers;

/** The component search across the SBOMs of every repo (RPS-2818). */
@DisplayName("SBOM component search (RPS-2818)")
class SbomComponentSearchIT extends AbstractPatIT {

  private static final String PATH = "/api/security/components";
  private static final String VERSION = "1.0.0";
  private static final String FORMAT = "cyclonedx";
  private static final String NAMES = "$.content[*].name";

  @Autowired private ArtifactSbomService sbomService;
  @Autowired private VulnerabilityScanRepository scanRepository;
  @Autowired private ApplicationEventPublisher events;

  /** A name no other test uses, so the search sees only this test's components. */
  private String prefix;

  @BeforeEach
  void setUp() {
    this.prefix = "c" + UUID.randomUUID().toString().substring(0, 8);
  }

  /**
   * A CycloneDX document of {@code <prefix>.grp:<prefix>-core 1.0} and {@code <prefix>-util 2.0}
   * (nested).
   */
  private byte[] document() {
    return """
        {"bomFormat":"CycloneDX","specVersion":"1.6","components":[
          {"type":"library","group":"%1$s.grp","name":"%1$s-core","version":"1.0",
            "purl":"pkg:maven/%1$s.grp/%1$s-core@1.0",
            "components":[{"type":"library","name":"%1$s-util","version":"2.0",
              "purl":"pkg:npm/%%40Team/%1$s-util@2.0"}]}
        ]}"""
        .formatted(this.prefix)
        .getBytes(StandardCharsets.UTF_8);
  }

  private void published(final Repo repo, final String artifact) {
    final var target = new SbomTarget(repo.getId(), RepoType.NPM.name(), artifact, VERSION);

    assertThat(this.sbomService.storePublished(target, this.document(), "sbom.json")).isTrue();
  }

  private void generated(final Repo repo, final String artifact) throws IOException {
    final var scan = new VulnerabilityScan();
    scan.setRepo(repo);
    scan.setArtifactName(artifact);
    scan.setArtifactVersion(VERSION);
    scan.setStatus(ScanStatus.COMPLETED);
    scan.setHighestSeverity(Severity.LOW);
    scan.setStartedAt(Instant.now());
    scan.setCompletedAt(Instant.now());
    final var scanId = this.scanRepository.saveAndFlush(scan).getId();
    final var bytes = this.document();

    this.sbomService.storeGenerated(
        scanId,
        new SbomInfo(FORMAT, "1.6", 2, bytes.length, "abc"),
        ArtifactSbomService.gzip(new ByteArrayInputStream(bytes)));
  }

  private String search(final MockHttpServletRequestBuilder request) throws Exception {
    return this.perform(request.header(AUTHORIZATION, this.userBearerToken()))
        .andExpect(MockMvcResultMatchers.status().isOk())
        .andReturn()
        .getResponse()
        .getContentAsString();
  }

  @Test
  @DisplayName("finds the components whose name starts with q, ignoring case, nested ones too")
  void findsByNamePrefix() throws Exception {
    final var repo = this.seedRepo(RepoType.NPM, uniqueRepoName("cmp"));
    this.published(repo, "lib");

    final var all = this.search(get(PATH).param("q", this.prefix.toUpperCase(Locale.ROOT)));
    final var body = this.search(get(PATH).param("q", this.prefix + "-UTIL"));

    assertThat(JsonPath.<List<String>>read(all, NAMES))
        .containsExactlyInAnyOrder(
            this.prefix + ".grp:" + this.prefix + "-core", this.prefix + "-util");
    assertThat(JsonPath.<Integer>read(all, "$.page.totalElements")).isEqualTo(2);
    assertThat(JsonPath.<List<String>>read(body, NAMES)).containsExactly(this.prefix + "-util");
    assertThat(JsonPath.<String>read(body, "$.content[0].repoName")).isEqualTo(repo.getName());
    assertThat(JsonPath.<String>read(body, "$.content[0].repoType")).isEqualTo("NPM");
    assertThat(JsonPath.<String>read(body, "$.content[0].artifactName")).isEqualTo("lib");
    assertThat(JsonPath.<String>read(body, "$.content[0].artifactVersion")).isEqualTo(VERSION);
    assertThat(JsonPath.<String>read(body, "$.content[0].format")).isEqualTo(FORMAT);
    assertThat(JsonPath.<String>read(body, "$.content[0].source")).isEqualTo("PUBLISHED");
    assertThat(JsonPath.<String>read(body, "$.content[0].version")).isEqualTo("2.0");
    assertThat(JsonPath.<String>read(body, "$.content[0].type")).isEqualTo("library");
  }

  @Test
  @DisplayName("finds a component by the start of its purl, ignoring case")
  void findsByPurlPrefix() throws Exception {
    final var repo = this.seedRepo(RepoType.NPM, uniqueRepoName("cmp"));
    this.published(repo, "lib");

    final var body = this.search(get(PATH).param("q", "PKG:npm/%40team/" + this.prefix));

    assertThat(JsonPath.<List<String>>read(body, "$.content[*].purl"))
        .containsExactly("pkg:npm/%40Team/" + this.prefix + "-util@2.0");
  }

  @Test
  @DisplayName("with a version, finds only that component version exactly")
  void findsAnExactVersion() throws Exception {
    final var repo = this.seedRepo(RepoType.NPM, uniqueRepoName("cmp"));
    this.published(repo, "lib");

    final var exact =
        this.search(get(PATH).param("q", this.prefix).param("componentVersion", "2.0"));
    final var none = this.search(get(PATH).param("q", this.prefix).param("componentVersion", "2"));

    assertThat(JsonPath.<List<String>>read(exact, NAMES)).containsExactly(this.prefix + "-util");
    assertThat(JsonPath.<Integer>read(none, "$.page.totalElements")).isZero();
  }

  @Test
  @DisplayName("takes the LIKE wildcards in q literally")
  void takesWildcardsLiterally() throws Exception {
    final var repo = this.seedRepo(RepoType.NPM, uniqueRepoName("cmp"));
    this.published(repo, "lib");

    final var body = this.search(get(PATH).param("q", this.prefix.substring(0, 4) + "_"));

    assertThat(JsonPath.<Integer>read(body, "$.page.totalElements")).isZero();
  }

  @Test
  @DisplayName("answers every SBOM that lists the component, across repos, sorted by name")
  void findsAcrossRepos() throws Exception {
    final var first = this.seedRepo(RepoType.NPM, uniqueRepoName("cmp"));
    final var second = this.seedRepo(RepoType.NPM, uniqueRepoName("cmp"), true, null);
    this.published(first, "lib");
    this.generated(second, "app");

    final var body =
        this.search(get(PATH).param("q", this.prefix + "-util").param("sort", "name,desc"));

    assertThat(JsonPath.<List<String>>read(body, "$.content[*].repoName"))
        .containsExactlyInAnyOrder(first.getName(), second.getName());
    assertThat(JsonPath.<List<String>>read(body, "$.content[*].source"))
        .containsExactlyInAnyOrder("PUBLISHED", "GENERATED");
  }

  @Test
  @DisplayName("a newer SBOM of the version replaces its components")
  void replacingTheSbomReplacesItsComponents() throws Exception {
    final var repo = this.seedRepo(RepoType.NPM, uniqueRepoName("cmp"));
    this.published(repo, "lib");
    this.published(repo, "lib");

    final var body = this.search(get(PATH).param("q", this.prefix));

    assertThat(JsonPath.<Integer>read(body, "$.page.totalElements")).isEqualTo(2);
  }

  @Test
  @DisplayName("deleting the version takes its components out of the search")
  void deletingTheVersionTakesItsComponents() throws Exception {
    final var repo = this.seedRepo(RepoType.NPM, uniqueRepoName("cmp"));
    this.generated(repo, "lib");
    this.published(repo, "lib");

    this.events.publishEvent(
        new ArtifactVersionDeletedEvent(
            repo.getId(), RepoType.NPM.name(), repo.getName(), "lib", VERSION));

    final var body = this.search(get(PATH).param("q", this.prefix));

    assertThat(JsonPath.<Integer>read(body, "$.page.totalElements")).isZero();
  }

  @Test
  @DisplayName("the SBOM list says how many of its components are searchable")
  void listsTheIndexedComponentCount() throws Exception {
    final var repo = this.seedRepo(RepoType.NPM, uniqueRepoName("cmp"));
    this.published(repo, "lib");

    final var body =
        this.search(get("/api/repos/" + repo.getName() + "/artifacts/lib/versions/1.0.0/sboms"));

    assertThat(JsonPath.<Integer>read(body, "$[0].indexedComponentCount")).isEqualTo(2);
  }

  @Test
  @DisplayName("an anonymous caller is 401 and a token without repo:read is 403")
  void refusesCallersThatCannotRead() throws Exception {
    final var user = this.createUser(uniqueUsername("cmp"), UserRole.USER);
    final var request = get(PATH).param("q", this.prefix);

    this.perform(request).andExpect(MockMvcResultMatchers.status().isUnauthorized());
    this.perform(
            get(PATH)
                .param("q", this.prefix)
                .header(
                    AUTHORIZATION, "Bearer " + this.seedPat(user, TokenScope.SCAN_READ).secret()))
        .andExpect(MockMvcResultMatchers.status().isForbidden());
    this.perform(
            get(PATH)
                .param("q", this.prefix)
                .header(
                    AUTHORIZATION, "Bearer " + this.seedPat(user, TokenScope.REPO_READ).secret()))
        .andExpect(MockMvcResultMatchers.status().isOk());
  }

  @Test
  @DisplayName("without q, a component version alone finds that version of every component")
  void findsAVersionWithoutQ() throws Exception {
    final var repo = this.seedRepo(RepoType.NPM, uniqueRepoName("cmp"));
    this.published(repo, "lib");
    final var version = "2.0." + this.prefix;

    final var none = this.search(get(PATH).param("q", " ").param("componentVersion", version));
    final var all = this.search(get(PATH).param("size", "1"));

    assertThat(JsonPath.<Integer>read(none, "$.page.totalElements")).isZero();
    assertThat(JsonPath.<Integer>read(all, "$.page.totalElements")).isGreaterThanOrEqualTo(2);
  }

  @Test
  @DisplayName("an unknown sort is 400 validationError")
  void refusesAnUnknownSort() throws Exception {
    final var body =
        this.perform(
                get(PATH)
                    .param("q", this.prefix)
                    .param("sort", "repoName")
                    .header(AUTHORIZATION, this.userBearerToken()))
            .andExpect(MockMvcResultMatchers.status().isBadRequest())
            .andReturn()
            .getResponse()
            .getContentAsString();

    assertProblem(body, "validationError");
  }
}
