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

import io.repsy.libs.scanner.trivy.ScanJobStatus;
import io.repsy.scanner.trivy.dtos.ScanJob;
import java.io.IOException;
import java.nio.file.Files;
import java.time.Instant;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

@Slf4j
@Component
public class InMemoryJobStore implements JobStore {

  private static final Set<ScanJobStatus> TERMINAL_STATUSES =
      Set.of(ScanJobStatus.COMPLETED, ScanJobStatus.FAILED);

  private final ConcurrentHashMap<String, ScanJob> jobs = new ConcurrentHashMap<>();

  @Override
  public boolean putIfAbsent(final String scanId, final ScanJob job) {
    return this.jobs.putIfAbsent(scanId, job) == null;
  }

  @Override
  public Optional<ScanJob> get(final String scanId) {
    return Optional.ofNullable(this.jobs.get(scanId));
  }

  @Override
  public void update(final String scanId, final ScanJob updated) {
    this.jobs.put(scanId, updated);
  }

  @Override
  public void removeCompletedBefore(final Instant threshold) {
    this.jobs
        .entrySet()
        .removeIf(
            entry -> {
              final var expired = isExpired(entry.getValue(), threshold);

              if (expired) {
                deleteSbom(entry.getValue());
              }

              return expired;
            });
  }

  private static boolean isExpired(final ScanJob job, final Instant threshold) {
    return TERMINAL_STATUSES.contains(job.status())
        && job.terminalAt() != null
        && job.terminalAt().isBefore(threshold);
  }

  // The SBOM file goes with its job, so a file outlives the job by one retention sweep at most.
  private static void deleteSbom(final ScanJob job) {
    final var sbom = job.sbom();
    final var path = sbom == null ? null : sbom.path();

    if (path == null) {
      return;
    }

    try {
      Files.deleteIfExists(path);
    } catch (final IOException exception) {
      log.warn("Failed to delete the SBOM file {} of scan {}", path, job.scanId(), exception);
    }
  }
}
