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
import io.repsy.libs.storage.core.dtos.BaseUsages;
import io.repsy.libs.storage.core.dtos.StoragePath;
import io.repsy.libs.storage.core.services.StorageStrategy;
import io.repsy.os.server.security.scan.sbom.dtos.SbomTarget;
import io.repsy.os.shared.usage.dtos.UsageChangedInfo;
import io.repsy.os.shared.usage.services.UsageUpdateService;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.Collection;
import java.util.Map;
import java.util.UUID;
import java.util.zip.GZIPOutputStream;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;

/**
 * The SBOM files of versions (RPS-2814). A document is kept gzipped in the storage of the repo's
 * type, under {@code sbom/<repoId>/}, beside the repo directories (whose names are UUIDs) and not
 * in them, so no listing of a repo shows it. Its bytes count toward the repo's disk usage.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ArtifactSbomService {

  static final String SBOM_DIRECTORY = "sbom";
  private static final String GZIP_CYCLONEDX_SUFFIX = ".cdx.json.gz";

  private final ArtifactSbomTxService sbomTxService;
  private final UsageUpdateService usageUpdateService;

  @Qualifier("storageStrategiesByRepoType")
  private final Map<String, StorageStrategy> storageStrategiesByRepoType;

  /** Reads a document and answers it gzipped. */
  public static byte[] gzip(final InputStream document) throws IOException {
    final var out = new ByteArrayOutputStream();

    try (var gzip = new GZIPOutputStream(out)) {
      document.transferTo(gzip);
    }

    return out.toByteArray();
  }

  /**
   * Stores the SBOM the scanner made for a completed scan and records it in place of the version's
   * earlier one, whose file is then taken away. Nothing is kept when the scan is gone by then.
   */
  public void storeGenerated(final UUID scanId, final SbomInfo info, final byte[] gzipped) {
    final var target = this.sbomTxService.findScanTarget(scanId).orElse(null);

    if (target == null) {
      log.debug("Not storing the SBOM of scan {}: the scan is gone", scanId);
      return;
    }

    final var storageKey = storageKey(target.repoId(), UUID.randomUUID());
    this.write(target, storageKey, gzipped);

    try {
      final var replacement = this.sbomTxService.replaceGenerated(scanId, target, info, storageKey);
      final var replaced = replacement.replacedStorageKey();

      if (!replacement.stored()) {
        this.delete(target.repoType(), target.repoId(), storageKey);
      } else if (replaced != null) {
        this.delete(target.repoType(), target.repoId(), replaced);
      }
    } catch (final RuntimeException exception) {
      this.delete(target.repoType(), target.repoId(), storageKey);
      throw exception;
    }
  }

  /** Takes away the files of SBOM rows that were deleted with their version. */
  public void deleteFiles(
      final String repoType, final UUID repoId, final Collection<String> storageKeys) {
    for (final var storageKey : storageKeys) {
      this.delete(repoType, repoId, storageKey);
    }
  }

  /**
   * Takes away every SBOM file of a repo that is being deleted. The usage is not updated: it lives
   * on the repo row, which goes with the repo.
   */
  public void deleteRepo(final String repoType, final UUID repoId) {
    this.strategy(repoType).delete(StoragePath.ofPath(SBOM_DIRECTORY + "/" + repoId));
  }

  static String storageKey(final UUID repoId, final UUID fileId) {
    return SBOM_DIRECTORY + "/" + repoId + "/" + fileId + GZIP_CYCLONEDX_SUFFIX;
  }

  private void write(final SbomTarget target, final String storageKey, final byte[] gzipped) {
    final var usages =
        this.strategy(target.repoType())
            .write(
                target.repoId().toString(),
                StoragePath.ofPath(storageKey),
                new ByteArrayInputStream(gzipped));

    this.usageUpdateService.updateUsage(new UsageChangedInfo(target.repoId(), usages));
  }

  // Never throws: a file that cannot be taken away is logged, and the row is gone either way.
  private void delete(final String repoType, final UUID repoId, final String storageKey) {
    try {
      final var strategy = this.strategy(repoType);
      final var path = StoragePath.ofPath(storageKey);
      final var size = strategy.calculatePathUsage(path);
      strategy.delete(path);
      this.usageUpdateService.updateUsage(new UsageChangedInfo(repoId, BaseUsages.ofDisk(-size)));
    } catch (final RuntimeException exception) {
      log.warn("Failed to delete the SBOM file {}", storageKey, exception);
    }
  }

  private StorageStrategy strategy(final String repoType) {
    final var strategy = this.storageStrategiesByRepoType.get(repoType);

    if (strategy == null) {
      throw new IllegalStateException("No storage for repo type " + repoType);
    }

    return strategy;
  }
}
