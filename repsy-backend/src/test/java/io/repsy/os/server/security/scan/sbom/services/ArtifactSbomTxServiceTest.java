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
package io.repsy.os.server.security.scan.sbom.services;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.repsy.libs.scanner.dtos.SbomInfo;
import io.repsy.os.server.security.scan.entities.VulnerabilityScan;
import io.repsy.os.server.security.scan.repositories.VulnerabilityFindingRepository;
import io.repsy.os.server.security.scan.repositories.VulnerabilityScanRepository;
import io.repsy.os.server.security.scan.sbom.dtos.SbomComponent;
import io.repsy.os.server.security.scan.sbom.dtos.SbomDocument;
import io.repsy.os.server.security.scan.sbom.dtos.SbomSource;
import io.repsy.os.server.security.scan.sbom.dtos.SbomTarget;
import io.repsy.os.server.security.scan.sbom.entities.ArtifactSbom;
import io.repsy.os.server.security.scan.sbom.entities.ArtifactSbomComponent;
import io.repsy.os.server.security.scan.sbom.repositories.ArtifactSbomComponentRepository;
import io.repsy.os.server.security.scan.sbom.repositories.ArtifactSbomRepository;
import io.repsy.os.shared.repo.entities.Repo;
import io.repsy.protocols.shared.repo.dtos.RepoType;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;

@DisplayName("ArtifactSbomTxService")
class ArtifactSbomTxServiceTest {

  private static final UUID SCAN_ID = UUID.randomUUID();
  private static final UUID REPO_ID = UUID.randomUUID();
  private static final SbomTarget TARGET = new SbomTarget(REPO_ID, "NPM", "lib", "1.0.0");
  private static final SbomInfo INFO = new SbomInfo("cyclonedx", "1.6", 4, 10, "abc");

  private final ArtifactSbomRepository sbomRepository = mock(ArtifactSbomRepository.class);
  private final VulnerabilityScanRepository scanRepository =
      mock(VulnerabilityScanRepository.class);
  private final ArtifactSbomComponentRepository componentRepository =
      mock(ArtifactSbomComponentRepository.class);
  private final ArtifactSbomTxService service =
      new ArtifactSbomTxService(
          this.sbomRepository,
          this.scanRepository,
          mock(VulnerabilityFindingRepository.class),
          this.componentRepository);

  @BeforeEach
  void savesWhatItIsGiven() {
    when(this.sbomRepository.saveAndFlush(any())).thenAnswer(call -> call.getArgument(0));
  }

  private void scanIsLocked() {
    when(this.scanRepository.lockAllByRepoIdAndArtifactNameAndArtifactVersion(
            REPO_ID, "lib", "1.0.0"))
        .thenReturn(List.of(SCAN_ID.toString()));
  }

  private Optional<ArtifactSbom> existing() {
    return this.sbomRepository.findByRepoIdAndArtifactNameAndArtifactVersionAndFormatAndSource(
        REPO_ID, "lib", "1.0.0", "cyclonedx", SbomSource.GENERATED);
  }

  @Test
  @DisplayName("finds the version a scan covered")
  void findsTheScanTarget() {
    final var repo = new Repo();
    repo.setId(REPO_ID);
    repo.setType(RepoType.NPM);
    final var scan = new VulnerabilityScan();
    scan.setRepo(repo);
    scan.setArtifactName("lib");
    scan.setArtifactVersion("1.0.0");
    when(this.scanRepository.findById(SCAN_ID)).thenReturn(Optional.of(scan));

    assertThat(this.service.findScanTarget(SCAN_ID)).contains(TARGET);
  }

  @Test
  @DisplayName("finds nothing for a scan that is gone or a repo without a type")
  void findsNoTarget() {
    final var repo = new Repo();
    final var scan = new VulnerabilityScan();
    scan.setRepo(repo);
    when(this.scanRepository.findById(SCAN_ID)).thenReturn(Optional.of(scan));

    assertThat(this.service.findScanTarget(SCAN_ID)).isEmpty();
    assertThat(this.service.findScanTarget(UUID.randomUUID())).isEmpty();
  }

  @Test
  @DisplayName("stores nothing when the scan of the version is gone")
  void discardsWhenTheScanIsGone() {
    when(this.scanRepository.lockAllByRepoIdAndArtifactNameAndArtifactVersion(
            REPO_ID, "lib", "1.0.0"))
        .thenReturn(List.of());

    final var replacement = this.service.replaceGenerated(SCAN_ID, TARGET, INFO, "new", List.of());

    assertThat(replacement.stored()).isFalse();
    verify(this.sbomRepository, never()).saveAndFlush(any());
  }

  @Test
  @DisplayName("stores a first SBOM of the version")
  void storesAFirstSbom() {
    this.scanIsLocked();
    when(this.existing()).thenReturn(Optional.empty());

    final var replacement = this.service.replaceGenerated(SCAN_ID, TARGET, INFO, "new", List.of());

    final var saved = ArgumentCaptor.forClass(ArtifactSbom.class);
    verify(this.sbomRepository).saveAndFlush(saved.capture());
    assertThat(replacement.stored()).isTrue();
    assertThat(replacement.replacedStorageKey()).isNull();
    assertThat(saved.getValue().getSource()).isEqualTo(SbomSource.GENERATED);
    assertThat(saved.getValue().getStorageKey()).isEqualTo("new");
    assertThat(saved.getValue().getComponentCount()).isEqualTo(4);
    assertThat(saved.getValue().getScanId()).isEqualTo(SCAN_ID);
    assertThat(saved.getValue().getCreatedAt()).isNotNull();
  }

  @Test
  @DisplayName("replaces the SBOM of the version, with the new time, and answers the old file")
  void replacesTheSbom() {
    this.scanIsLocked();
    final var old = new ArtifactSbom();
    old.setStorageKey("old");
    old.setCreatedAt(Instant.EPOCH);
    when(this.existing()).thenReturn(Optional.of(old));

    final var replacement = this.service.replaceGenerated(SCAN_ID, TARGET, INFO, "new", List.of());

    verify(this.sbomRepository).saveAndFlush(old);
    assertThat(replacement.replacedStorageKey()).isEqualTo("old");
    assertThat(old.getStorageKey()).isEqualTo("new");
    assertThat(old.getCreatedAt()).isAfter(Instant.EPOCH);
  }

  private static SbomComponent component(final String name, final @Nullable String purl) {
    return new SbomComponent(name, Set.of(name), "1.0", purl, "library", List.of());
  }

  @SuppressWarnings("unchecked")
  private List<ArtifactSbomComponent> indexed() {
    final var rows = ArgumentCaptor.forClass(Iterable.class);
    verify(this.componentRepository).saveAll(rows.capture());
    final var list = new ArrayList<ArtifactSbomComponent>();
    rows.getValue().forEach(row -> list.add((ArtifactSbomComponent) row));
    return list;
  }

  @Test
  @DisplayName("indexes the components of the SBOM in place of its earlier ones, each once")
  void indexesTheComponents() {
    this.scanIsLocked();
    final var old = new ArtifactSbom();
    old.setId(UUID.randomUUID());
    old.setStorageKey("old");
    when(this.existing()).thenReturn(Optional.of(old));

    this.service.replaceGenerated(
        SCAN_ID,
        TARGET,
        INFO,
        "new",
        List.of(
            component("Lodash", "pkg:npm/Lodash@1.0"),
            component("Lodash", "pkg:npm/Lodash@1.0"),
            component("x".repeat(600), null)));

    verify(this.componentRepository).deleteBySbomId(old.getId());
    final var rows = this.indexed();
    assertThat(rows).hasSize(2);
    assertThat(rows.getFirst().getNameKey()).isEqualTo("lodash");
    assertThat(rows.getFirst().getPurlKey()).isEqualTo("pkg:npm/lodash@1.0");
    assertThat(rows.getFirst().getSbomId()).isEqualTo(old.getId());
    assertThat(rows.get(1).getName()).hasSize(512);
    assertThat(rows.get(1).getPurlKey()).isNull();
    assertThat(old.getIndexedComponentCount()).isEqualTo(2);
  }

  @Test
  @DisplayName("indexes at most the cap of components of a published SBOM")
  void capsTheIndexedComponents() {
    final var components = new ArrayList<SbomComponent>();

    for (int i = 0; i <= ArtifactSbomTxService.MAX_INDEXED_COMPONENTS; i++) {
      components.add(component("c" + i, null));
    }

    this.service.replacePublished(
        TARGET, new SbomDocument("spdx", "2.3", components.size()), 1, "abc", "new", components);

    final var saved = ArgumentCaptor.forClass(ArtifactSbom.class);
    verify(this.sbomRepository).saveAndFlush(saved.capture());
    assertThat(saved.getValue().getIndexedComponentCount())
        .isEqualTo(ArtifactSbomTxService.MAX_INDEXED_COMPONENTS);
    assertThat(this.indexed()).hasSize(ArtifactSbomTxService.MAX_INDEXED_COMPONENTS);
  }

  @Test
  @DisplayName("searches by a lower case prefix with the LIKE wildcards taken literally")
  void searchesByAnEscapedPrefix() {
    this.service.searchComponents(" Lo%d_a\\ ", null, PageRequest.of(0, 10));
    this.service.searchComponents("lodash", " 4.17.21 ", PageRequest.of(1, 5, Sort.by("purl")));

    verify(this.componentRepository)
        .findByPrefix("lo\\%d\\_a\\\\%", PageRequest.of(0, 10, Sort.by("name", "id")));
    verify(this.componentRepository)
        .findByPrefixAndVersion("lodash%", "4.17.21", PageRequest.of(1, 5, Sort.by("purl", "id")));
  }

  @Test
  @DisplayName("without text, searches every component or one version of all of them")
  void searchesWithoutText() {
    this.service.searchComponents(null, " ", PageRequest.of(0, 10));
    this.service.searchComponents(" ", "1.0", PageRequest.of(0, 10));

    verify(this.componentRepository).findAllMatches(PageRequest.of(0, 10, Sort.by("name", "id")));
    verify(this.componentRepository)
        .findByVersion("1.0", PageRequest.of(0, 10, Sort.by("name", "id")));
  }
}
