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
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.repsy.libs.scanner.dtos.SbomInfo;
import io.repsy.libs.storage.core.dtos.BaseUsages;
import io.repsy.libs.storage.core.dtos.StoragePath;
import io.repsy.libs.storage.core.services.StorageStrategy;
import io.repsy.os.server.security.scan.sbom.dtos.SbomReplacement;
import io.repsy.os.server.security.scan.sbom.dtos.SbomTarget;
import io.repsy.os.shared.usage.services.UsageUpdateService;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.zip.GZIPInputStream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

@DisplayName("ArtifactSbomService")
class ArtifactSbomServiceTest {

  private static final UUID SCAN_ID = UUID.randomUUID();
  private static final UUID REPO_ID = UUID.randomUUID();
  private static final SbomTarget TARGET = new SbomTarget(REPO_ID, "NPM", "lib", "1.0.0");
  private static final SbomInfo INFO = new SbomInfo("cyclonedx", "1.6", 1, 10, "abc");
  private static final byte[] GZIPPED = {1, 2, 3};
  private static final String OLD_KEY = "sbom/" + REPO_ID + "/old.cdx.json.gz";

  private final ArtifactSbomTxService txService = mock(ArtifactSbomTxService.class);
  private final UsageUpdateService usageUpdateService = mock(UsageUpdateService.class);
  private final StorageStrategy storage = mock(StorageStrategy.class);
  private final ArtifactSbomService service =
      new ArtifactSbomService(
          this.txService, this.usageUpdateService, new ObjectMapper(), Map.of("NPM", this.storage));

  private static StoragePath pathOf(final String key) {
    return argThat(path -> path != null && path.getPath().equals(key));
  }

  private static StoragePath newSbomPath() {
    return argThat(
        path ->
            path != null
                && path.getPath().startsWith("sbom/" + REPO_ID + "/")
                && !path.getPath().equals(OLD_KEY));
  }

  private void scanCovers() {
    when(this.txService.findScanTarget(SCAN_ID)).thenReturn(Optional.of(TARGET));
    when(this.storage.write(any(), any(), any())).thenReturn(BaseUsages.ofDisk(3));
  }

  @Test
  @DisplayName("gzips a document")
  void gzipsADocument() throws IOException {
    final var gzipped =
        ArtifactSbomService.gzip(new ByteArrayInputStream("{}".getBytes(StandardCharsets.UTF_8)));

    try (var in = new GZIPInputStream(new ByteArrayInputStream(gzipped))) {
      assertThat(new String(in.readAllBytes(), StandardCharsets.UTF_8)).isEqualTo("{}");
    }
  }

  @Test
  @DisplayName("stores nothing when the scan is gone")
  void storesNothingWhenTheScanIsGone() {
    when(this.txService.findScanTarget(SCAN_ID)).thenReturn(Optional.empty());

    this.service.storeGenerated(SCAN_ID, INFO, GZIPPED);

    verify(this.storage, never()).write(any(), any(), any());
  }

  @Test
  @DisplayName("writes the file, records it and takes away the file it replaced")
  void replacesTheOldFile() {
    this.scanCovers();
    when(this.txService.replaceGenerated(any(), any(), any(), any(), any()))
        .thenReturn(SbomReplacement.stored(OLD_KEY));

    this.service.storeGenerated(SCAN_ID, INFO, GZIPPED);

    verify(this.storage).write(any(), newSbomPath(), any());
    verify(this.storage).delete(pathOf(OLD_KEY));
    verify(this.storage, never()).delete(newSbomPath());
  }

  @Test
  @DisplayName("takes the new file away again when the version went meanwhile")
  void takesTheNewFileAwayWhenDiscarded() {
    this.scanCovers();
    when(this.txService.replaceGenerated(any(), any(), any(), any(), any()))
        .thenReturn(SbomReplacement.discarded());

    this.service.storeGenerated(SCAN_ID, INFO, GZIPPED);

    verify(this.storage).delete(newSbomPath());
  }

  @Test
  @DisplayName("takes the new file away again when recording it fails")
  void takesTheNewFileAwayWhenRecordingFails() {
    this.scanCovers();
    when(this.txService.replaceGenerated(any(), any(), any(), any(), any()))
        .thenThrow(new IllegalStateException("database down"));

    assertThatThrownBy(() -> this.service.storeGenerated(SCAN_ID, INFO, GZIPPED))
        .isInstanceOf(IllegalStateException.class);
    verify(this.storage).delete(newSbomPath());
  }

  @Test
  @DisplayName("deletes the files of deleted rows, and a failure does not stop the others")
  void deletesFiles() {
    doThrow(new IllegalStateException("disk")).when(this.storage).delete(pathOf("a"));

    this.service.deleteFiles("NPM", REPO_ID, List.of("a", "b"));

    verify(this.storage).delete(pathOf("b"));
  }

  @Test
  @DisplayName("deletes the SBOM directory of a deleted repo")
  void deletesTheRepoDirectory() {
    this.service.deleteRepo("NPM", REPO_ID);

    verify(this.storage).delete(pathOf("sbom/" + REPO_ID));
  }

  @Test
  @DisplayName("fails on a repo type without storage")
  void failsOnAnUnknownRepoType() {
    assertThatThrownBy(() -> this.service.deleteRepo("CARGO", REPO_ID))
        .isInstanceOf(IllegalStateException.class);
  }

  private static final byte[] SPDX =
      "{\"spdxVersion\":\"SPDX-2.3\",\"packages\":[{\"name\":\"a\"}]}"
          .getBytes(StandardCharsets.UTF_8);

  @Test
  @DisplayName("ignores a published SBOM that is too large")
  void ignoresATooLargePublishedSbom() {
    final var bytes = new byte[(int) ArtifactSbomService.MAX_PUBLISHED_BYTES + 1];

    assertThat(this.service.storePublished(TARGET, bytes, "big.json")).isFalse();
    verify(this.storage, never()).write(any(), any(), any());
  }

  @Test
  @DisplayName("ignores a published file that is not JSON or not an SBOM")
  void ignoresAPublishedFileThatIsNoSbom() {
    final var notJson = "not json".getBytes(StandardCharsets.UTF_8);
    final var otherJson = "{\"name\":\"x\"}".getBytes(StandardCharsets.UTF_8);

    assertThat(this.service.storePublished(TARGET, notJson, "a.json")).isFalse();
    assertThat(this.service.storePublished(TARGET, otherJson, "b.json")).isFalse();
    verify(this.storage, never()).write(any(), any(), any());
  }

  @Test
  @DisplayName("keeps a published SPDX document and takes away the file it replaced")
  void keepsAPublishedSbom() {
    when(this.storage.write(any(), any(), any())).thenReturn(BaseUsages.ofDisk(3));
    when(this.txService.replacePublished(any(), any(), anyLong(), any(), any(), any()))
        .thenReturn(OLD_KEY);

    assertThat(this.service.storePublished(TARGET, SPDX, "a.spdx.json")).isTrue();

    verify(this.txService)
        .replacePublished(
            any(),
            argThat(document -> document != null && "spdx".equals(document.format())),
            anyLong(),
            any(),
            argThat(key -> key != null && key.endsWith(".spdx.json.gz")),
            any());
    verify(this.storage).delete(pathOf(OLD_KEY));
  }

  @Test
  @DisplayName("takes the new published file away again when recording it fails")
  void takesThePublishedFileAwayWhenRecordingFails() {
    when(this.storage.write(any(), any(), any())).thenReturn(BaseUsages.ofDisk(3));
    when(this.txService.replacePublished(any(), any(), anyLong(), any(), any(), any()))
        .thenThrow(new IllegalStateException("database down"));

    assertThat(this.service.storePublished(TARGET, SPDX, "a.spdx.json")).isFalse();
    verify(this.storage).delete(newSbomPath());
  }
}
