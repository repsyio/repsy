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

import io.repsy.libs.scanner.dtos.SbomInfo;
import io.repsy.os.server.security.scan.repositories.VulnerabilityScanRepository;
import io.repsy.os.server.security.scan.sbom.dtos.SbomReplacement;
import io.repsy.os.server.security.scan.sbom.dtos.SbomSource;
import io.repsy.os.server.security.scan.sbom.dtos.SbomTarget;
import io.repsy.os.server.security.scan.sbom.entities.ArtifactSbom;
import io.repsy.os.server.security.scan.sbom.repositories.ArtifactSbomRepository;
import java.util.Optional;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** The rows of the SBOMs of versions (RPS-2814). */
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class ArtifactSbomTxService {

  private final ArtifactSbomRepository sbomRepository;
  private final VulnerabilityScanRepository scanRepository;

  /**
   * The version a scan covered, or empty when the scan is gone (its version or repo was deleted).
   */
  public Optional<SbomTarget> findScanTarget(final UUID scanId) {
    return this.scanRepository
        .findById(scanId)
        .flatMap(
            scan -> {
              final var type = scan.getRepo().getType();

              return type == null
                  ? Optional.empty()
                  : Optional.of(
                      new SbomTarget(
                          scan.getRepo().getId(),
                          type.name(),
                          scan.getArtifactName(),
                          scan.getArtifactVersion()));
            });
  }

  /**
   * Records the SBOM the scanner made for a completed scan, in place of the GENERATED SBOM of the
   * version in the same format. The scans of the version are locked first, oldest first, as a
   * delete of the version locks them (VulnerabilityScanTxService#deleteScansForVersion), which
   * takes the SBOM rows in the same transaction: either the delete waits and then takes this row,
   * or this sees the scan gone and stores nothing.
   */
  @Transactional
  public SbomReplacement replaceGenerated(
      final UUID scanId, final SbomTarget target, final SbomInfo info, final String storageKey) {

    final var locked =
        this.scanRepository.lockAllByRepoIdAndArtifactNameAndArtifactVersion(
            target.repoId(), target.artifactName(), target.artifactVersion());

    if (!locked.contains(scanId.toString())) {
      return SbomReplacement.discarded();
    }

    final var existing =
        this.sbomRepository.findByRepoIdAndArtifactNameAndArtifactVersionAndFormatAndSource(
            target.repoId(),
            target.artifactName(),
            target.artifactVersion(),
            info.format(),
            SbomSource.GENERATED);
    final var sbom = existing.orElseGet(() -> newGenerated(target, info.format()));
    final var replaced = existing.map(ArtifactSbom::getStorageKey).orElse(null);

    sbom.setScanId(scanId);
    sbom.setSpecVersion(info.specVersion());
    sbom.setComponentCount(info.componentCount());
    sbom.setSizeBytes(info.sizeBytes());
    sbom.setSha256(info.sha256());
    sbom.setStorageKey(storageKey);
    this.sbomRepository.save(sbom);

    return SbomReplacement.stored(replaced);
  }

  private static ArtifactSbom newGenerated(final SbomTarget target, final String format) {
    final var sbom = new ArtifactSbom();
    sbom.setRepoId(target.repoId());
    sbom.setArtifactName(target.artifactName());
    sbom.setArtifactVersion(target.artifactVersion());
    sbom.setFormat(format);
    sbom.setSource(SbomSource.GENERATED);
    return sbom;
  }
}
