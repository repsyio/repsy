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
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import io.repsy.libs.scanner.dtos.FixStatus;
import io.repsy.libs.scanner.dtos.SbomInfo;
import io.repsy.libs.scanner.dtos.Severity;
import io.repsy.os.AbstractIT;
import io.repsy.os.server.security.scan.dtos.ScanStatus;
import io.repsy.os.server.security.scan.entities.VulnerabilityFinding;
import io.repsy.os.server.security.scan.entities.VulnerabilityScan;
import io.repsy.os.server.security.scan.repositories.VulnerabilityFindingRepository;
import io.repsy.os.server.security.scan.repositories.VulnerabilityScanRepository;
import io.repsy.os.server.security.scan.sbom.services.ArtifactSbomService;
import io.repsy.os.shared.repo.entities.Repo;
import io.repsy.protocols.shared.repo.dtos.RepoType;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/** The SBOM routes of a version (RPS-2815): list, download and components. */
@DisplayName("SBOM routes of a version (RPS-2815)")
class SbomControllerIT extends AbstractIT {

  private static final String VERSION = "1.0.0";
  private static final String FORMAT = "cyclonedx";
  private static final String COMPONENTS = "/components";
  private static final String NAMES = "$.content[*].name";

  private static final String DOCUMENT =
      """
      {"bomFormat":"CycloneDX","specVersion":"1.6",
        "metadata":{"component":{"name":"subject","version":"1.0.0"}},
        "components":[
          {"type":"library","group":"org.example","name":"core","version":"1.0",
            "purl":"pkg:maven/org.example/core@1.0","licenses":[{"license":{"id":"Apache-2.0"}}]},
          {"type":"library","name":"openssl","version":"1.0","licenses":[{"license":{"name":"OpenSSL"}}]},
          {"type":"library","group":"@team","name":"ui","version":"2.0","purl":"pkg:npm/%40team/ui@2.0",
            "licenses":[{"expression":"MIT OR Apache-2.0"}],
            "components":[{"type":"library","name":"left-pad","version":"1.3.0",
              "purl":"pkg:npm/left-pad@1.3.0","licenses":[{"license":{"id":"MIT"}}]}]}
        ]}""";

  @Autowired private ArtifactSbomService sbomService;
  @Autowired private VulnerabilityScanRepository scanRepository;
  @Autowired private VulnerabilityFindingRepository findingRepository;

  /** A completed scan of {@code artifact@1.0.0} with one finding in openssl 1.0, and its SBOM. */
  private UUID scannedWithSbom(final Repo repo, final String artifact) throws IOException {
    final var scan = new VulnerabilityScan();
    scan.setRepo(repo);
    scan.setArtifactName(artifact);
    scan.setArtifactVersion(VERSION);
    scan.setStatus(ScanStatus.COMPLETED);
    scan.setHighestSeverity(Severity.HIGH);
    scan.setStartedAt(Instant.now());
    scan.setCompletedAt(Instant.now());
    final var scanId = this.scanRepository.saveAndFlush(scan).getId();

    final var finding = new VulnerabilityFinding();
    finding.setScan(this.scanRepository.getReferenceById(scanId));
    finding.setCveId("CVE-2026-0002");
    finding.setSeverity(Severity.HIGH);
    finding.setPackageName("openssl");
    finding.setPackageVersion("1.0");
    finding.setFixStatus(FixStatus.UNKNOWN);
    this.findingRepository.saveAndFlush(finding);

    final var bytes = DOCUMENT.getBytes(StandardCharsets.UTF_8);
    this.sbomService.storeGenerated(
        scanId,
        new SbomInfo(FORMAT, "1.6", 4, bytes.length, "abc"),
        ArtifactSbomService.gzip(new ByteArrayInputStream(bytes)));

    return scanId;
  }

  private Repo publicRepo() {
    return this.seedRepo(RepoType.NPM, uniqueRepoName("sbom"));
  }

  private static String sboms(final Repo repo, final String artifact) {
    return "/api/repos/"
        + repo.getName()
        + "/artifacts/"
        + artifact
        + "/versions/"
        + VERSION
        + "/sboms";
  }

  private String body(final MockHttpServletRequestBuilder request) throws Exception {
    return this.perform(request)
        .andExpect(status().isOk())
        .andReturn()
        .getResponse()
        .getContentAsString();
  }

  @Test
  @DisplayName("the list names the SBOM the scan made")
  void listsTheSbomOfAVersion() throws Exception {
    final var repo = this.publicRepo();
    final var scanId = this.scannedWithSbom(repo, "lib");

    final var body = this.body(get(sboms(repo, "lib")));

    assertThat(JsonPath.<List<String>>read(body, "$[*].format")).containsExactly(FORMAT);
    assertThat(JsonPath.<String>read(body, "$[0].source")).isEqualTo("GENERATED");
    assertThat(JsonPath.<String>read(body, "$[0].specVersion")).isEqualTo("1.6");
    assertThat(JsonPath.<Integer>read(body, "$[0].componentCount")).isEqualTo(4);
    assertThat(JsonPath.<String>read(body, "$[0].sha256")).isEqualTo("abc");
    assertThat(JsonPath.<String>read(body, "$[0].scanId")).isEqualTo(scanId.toString());
  }

  @Test
  @DisplayName("a version without an SBOM lists none")
  void listsNothingForAVersionWithoutSbom() throws Exception {
    final var repo = this.publicRepo();

    assertThat(this.body(get(sboms(repo, "nothing")))).isEqualTo("[]");
  }

  @Test
  @DisplayName("the download is the document, as an attachment named after the version")
  void downloadsTheDocument() throws Exception {
    final var repo = this.publicRepo();
    this.scannedWithSbom(repo, "lib");

    final var response =
        this.perform(get(sboms(repo, "lib") + "/" + FORMAT))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse();

    assertThat(response.getContentType()).isEqualTo("application/vnd.cyclonedx+json");
    assertThat(response.getHeader(HttpHeaders.CONTENT_DISPOSITION))
        .isEqualTo("attachment; filename=\"lib-1.0.0.cdx.json\"");
    assertThat(response.getContentAsString()).isEqualTo(DOCUMENT);
  }

  @Test
  @DisplayName("the panel's download asks for application/json and gets the same document as that")
  void downloadsTheDocumentAsJson() throws Exception {
    final var repo = this.publicRepo();
    this.scannedWithSbom(repo, "lib");

    final var response =
        this.perform(get(sboms(repo, "lib") + "/" + FORMAT).accept(MediaType.APPLICATION_JSON))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse();

    assertThat(response.getContentType()).isEqualTo(MediaType.APPLICATION_JSON_VALUE);
    assertThat(response.getHeader(HttpHeaders.CONTENT_DISPOSITION))
        .isEqualTo("attachment; filename=\"lib-1.0.0.cdx.json\"");
    assertThat(response.getContentAsString()).isEqualTo(DOCUMENT);
  }

  @Test
  @DisplayName("a missing SBOM, format or source is 404 sbomNotFound")
  void missingSbomIsNotFound() throws Exception {
    final var repo = this.publicRepo();
    this.scannedWithSbom(repo, "lib");

    for (final var path :
        List.of(
            sboms(repo, "other") + "/" + FORMAT,
            sboms(repo, "lib") + "/spdx",
            sboms(repo, "lib") + "/" + FORMAT + "?source=PUBLISHED",
            sboms(repo, "other") + "/" + FORMAT + COMPONENTS)) {
      final var body =
          this.perform(get(path))
              .andExpect(status().isNotFound())
              .andReturn()
              .getResponse()
              .getContentAsString();
      assertProblem(body, "sbomNotFound");
    }
  }

  @Test
  @DisplayName("the components are pages sorted by name, nested ones included")
  void pagesTheComponents() throws Exception {
    final var repo = this.publicRepo();
    this.scannedWithSbom(repo, "lib");
    final var path = sboms(repo, "lib") + "/" + FORMAT + COMPONENTS;

    final var first = this.body(get(path).param("size", "2"));
    final var second = this.body(get(path).param("size", "2").param("page", "1"));

    assertThat(JsonPath.<Integer>read(first, "$.page.totalElements")).isEqualTo(4);
    assertThat(JsonPath.<List<String>>read(first, NAMES)).containsExactly("@team/ui", "left-pad");
    assertThat(JsonPath.<List<String>>read(second, NAMES))
        .containsExactly("openssl", "org.example:core");
  }

  @Test
  @DisplayName("a component carries its purl, type, licences and the scan's findings in it")
  void describesAComponent() throws Exception {
    final var repo = this.publicRepo();
    this.scannedWithSbom(repo, "lib");
    final var path = sboms(repo, "lib") + "/" + FORMAT + COMPONENTS;

    final var body = this.body(get(path).param("sort", "findingCount,desc"));

    assertThat(JsonPath.<String>read(body, "$.content[0].name")).isEqualTo("openssl");
    assertThat(JsonPath.<Integer>read(body, "$.content[0].findingCount")).isEqualTo(1);
    assertThat(JsonPath.<List<String>>read(body, "$.content[0].licenses"))
        .containsExactly("OpenSSL");
    assertThat(JsonPath.<Integer>read(body, "$.content[1].findingCount")).isZero();

    final var core = this.body(get(path).param("q", "org.example"));

    assertThat(JsonPath.<String>read(core, "$.content[0].purl"))
        .isEqualTo("pkg:maven/org.example/core@1.0");
    assertThat(JsonPath.<String>read(core, "$.content[0].type")).isEqualTo("library");
    assertThat(JsonPath.<String>read(core, "$.content[0].version")).isEqualTo("1.0");
  }

  @Test
  @DisplayName("q matches the name or purl, license matches one licence exactly")
  void filtersTheComponents() throws Exception {
    final var repo = this.publicRepo();
    this.scannedWithSbom(repo, "lib");
    final var path = sboms(repo, "lib") + "/" + FORMAT + COMPONENTS;

    assertThat(JsonPath.<List<String>>read(this.body(get(path).param("q", "PKG:NPM")), NAMES))
        .containsExactly("@team/ui", "left-pad");
    assertThat(JsonPath.<List<String>>read(this.body(get(path).param("license", "mit")), NAMES))
        .containsExactly("left-pad");
    assertThat(
            JsonPath.<List<String>>read(
                this.body(get(path).param("license", "MIT OR Apache-2.0")), NAMES))
        .containsExactly("@team/ui");
  }

  @Test
  @DisplayName("an unknown sort property is 400")
  void unknownSortIsBadRequest() throws Exception {
    final var repo = this.publicRepo();
    this.scannedWithSbom(repo, "lib");

    this.perform(get(sboms(repo, "lib") + "/" + FORMAT + COMPONENTS).param("sort", "purl"))
        .andExpect(status().isBadRequest());
  }

  @Test
  @DisplayName("a scoped npm package is addressed under its scope")
  void scopedPackage() throws Exception {
    final var repo = this.publicRepo();
    this.scannedWithSbom(repo, "@team/pkg");
    final var base =
        "/api/repos/"
            + repo.getName()
            + "/scopes/team/artifacts/pkg/versions/"
            + VERSION
            + "/sboms";

    assertThat(JsonPath.<List<String>>read(this.body(get(base)), "$[*].format"))
        .containsExactly(FORMAT);
    assertThat(
            this.perform(get(base + "/" + FORMAT))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getHeader(HttpHeaders.CONTENT_DISPOSITION))
        .isEqualTo("attachment; filename=\"team-pkg-1.0.0.cdx.json\"");
    assertThat(
            JsonPath.<Integer>read(
                this.body(get(base + "/" + FORMAT + COMPONENTS)), "$.page.totalElements"))
        .isEqualTo(4);
  }

  @Test
  @DisplayName("an anonymous caller is refused on a private repo, as on the scan routes")
  void anonymousOnPrivateRepo() throws Exception {
    final var repo = this.seedRepo(RepoType.NPM, uniqueRepoName("sbom"), true, null);
    this.scannedWithSbom(repo, "lib");

    for (final var path :
        List.of(
            sboms(repo, "lib"),
            sboms(repo, "lib") + "/" + FORMAT,
            sboms(repo, "lib") + "/" + FORMAT + COMPONENTS)) {
      this.perform(get(path)).andExpect(status().isUnauthorized());
      this.perform(get(path).header(HttpHeaders.AUTHORIZATION, this.userBearerToken()))
          .andExpect(status().isOk());
    }
  }
}
