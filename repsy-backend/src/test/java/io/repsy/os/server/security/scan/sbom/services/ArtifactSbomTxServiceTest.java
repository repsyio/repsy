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
import io.repsy.os.server.security.scan.sbom.dtos.SbomSource;
import io.repsy.os.server.security.scan.sbom.dtos.SbomTarget;
import io.repsy.os.server.security.scan.sbom.entities.ArtifactSbom;
import io.repsy.os.server.security.scan.sbom.repositories.ArtifactSbomRepository;
import io.repsy.os.server.security.scan.entities.VulnerabilityScan;
import io.repsy.os.server.security.scan.repositories.VulnerabilityFindingRepository;
import io.repsy.os.server.security.scan.repositories.VulnerabilityScanRepository;
import io.repsy.os.shared.repo.entities.Repo;
import io.repsy.protocols.shared.repo.dtos.RepoType;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

@DisplayName("ArtifactSbomTxService")
class ArtifactSbomTxServiceTest {

  private static final UUID SCAN_ID = UUID.randomUUID();
  private static final UUID REPO_ID = UUID.randomUUID();
  private static final SbomTarget TARGET = new SbomTarget(REPO_ID, "NPM", "lib", "1.0.0");
  private static final SbomInfo INFO = new SbomInfo("cyclonedx", "1.6", 4, 10, "abc");

  private final ArtifactSbomRepository sbomRepository = mock(ArtifactSbomRepository.class);
  private final VulnerabilityScanRepository scanRepository =
      mock(VulnerabilityScanRepository.class);
  private final ArtifactSbomTxService service =
      new ArtifactSbomTxService(
          this.sbomRepository, this.scanRepository, mock(VulnerabilityFindingRepository.class));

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

    final var replacement = this.service.replaceGenerated(SCAN_ID, TARGET, INFO, "new");

    assertThat(replacement.stored()).isFalse();
    verify(this.sbomRepository, never()).save(any());
  }

  @Test
  @DisplayName("stores a first SBOM of the version")
  void storesAFirstSbom() {
    this.scanIsLocked();
    when(this.existing()).thenReturn(Optional.empty());

    final var replacement = this.service.replaceGenerated(SCAN_ID, TARGET, INFO, "new");

    final var saved = ArgumentCaptor.forClass(ArtifactSbom.class);
    verify(this.sbomRepository).save(saved.capture());
    assertThat(replacement.stored()).isTrue();
    assertThat(replacement.replacedStorageKey()).isNull();
    assertThat(saved.getValue().getSource()).isEqualTo(SbomSource.GENERATED);
    assertThat(saved.getValue().getStorageKey()).isEqualTo("new");
    assertThat(saved.getValue().getComponentCount()).isEqualTo(4);
    assertThat(saved.getValue().getScanId()).isEqualTo(SCAN_ID);
  }

  @Test
  @DisplayName("replaces the SBOM of the version and answers the old file")
  void replacesTheSbom() {
    this.scanIsLocked();
    final var old = new ArtifactSbom();
    old.setStorageKey("old");
    when(this.existing()).thenReturn(Optional.of(old));

    final var replacement = this.service.replaceGenerated(SCAN_ID, TARGET, INFO, "new");

    verify(this.sbomRepository).save(old);
    assertThat(replacement.replacedStorageKey()).isEqualTo("old");
    assertThat(old.getStorageKey()).isEqualTo("new");
  }
}
