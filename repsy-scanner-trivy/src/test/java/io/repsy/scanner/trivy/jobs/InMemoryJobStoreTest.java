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
package io.repsy.scanner.trivy.jobs;

import static org.assertj.core.api.Assertions.assertThat;

import io.repsy.libs.scanner.dtos.SbomInfo;
import io.repsy.libs.scanner.dtos.ScanOutcome;
import io.repsy.scanner.trivy.dtos.SbomOutcome;
import io.repsy.scanner.trivy.dtos.ScanJob;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class InMemoryJobStoreTest {

  @TempDir Path tempDir;

  private final InMemoryJobStore store = new InMemoryJobStore();

  private ScanJob completedWithSbom(final String scanId) throws IOException {
    final var file = Files.writeString(this.tempDir.resolve(scanId + ".cdx.json"), "{}");
    final var info = new SbomInfo(SbomInfo.CYCLONEDX, "1.6", 0, 2, "hash");
    return ScanJob.queued(scanId)
        .toRunning()
        .toCompleted(new ScanOutcome(List.of(), null), SbomOutcome.of(file, info));
  }

  @Test
  void deletesTheSbomFileWithAnExpiredJob() throws IOException {
    final var job = this.completedWithSbom("scan-1");
    this.store.putIfAbsent("scan-1", job);

    this.store.removeCompletedBefore(Instant.now().plusSeconds(60));

    assertThat(this.store.get("scan-1")).isEmpty();
    assertThat(job.sbom().path()).doesNotExist();
  }

  @Test
  void keepsTheSbomFileOfAJobThatHasNotExpired() throws IOException {
    final var job = this.completedWithSbom("scan-1");
    this.store.putIfAbsent("scan-1", job);

    this.store.removeCompletedBefore(Instant.now().minusSeconds(60));

    assertThat(this.store.get("scan-1")).contains(job);
    assertThat(job.sbom().path()).exists();
  }

  @Test
  void removesAnExpiredJobWithoutAnSbom() {
    this.store.putIfAbsent(
        "scan-1",
        ScanJob.queued("scan-1")
            .toRunning()
            .toCompleted(new ScanOutcome(List.of(), null), SbomOutcome.failed("sbomFailed")));
    this.store.putIfAbsent("scan-2", ScanJob.queued("scan-2").toFailed("boom"));

    this.store.removeCompletedBefore(Instant.now().plusSeconds(60));

    assertThat(this.store.get("scan-1")).isEmpty();
    assertThat(this.store.get("scan-2")).isEmpty();
  }
}
