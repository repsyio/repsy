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
package io.repsy.os.server.security.shared.schedulers;

import io.repsy.libs.scanner.dtos.SbomInfo;
import io.repsy.libs.scanner.trivy.ScanJobNotFoundException;
import io.repsy.libs.scanner.trivy.ScanJobStatusResponse;
import io.repsy.libs.scanner.trivy.TrivyScannerClientProperties;
import io.repsy.libs.scanner.trivy.TrivyScannerStatusClient;
import io.repsy.os.server.security.scan.dtos.ScanStatus;
import io.repsy.os.server.security.scan.entities.VulnerabilityScan;
import io.repsy.os.server.security.scan.repositories.VulnerabilityScanRepository;
import io.repsy.os.server.security.scan.sbom.services.ArtifactSbomService;
import io.repsy.os.server.security.scan.services.VulnerabilityScanTxService;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name = "repsy.security.scanner", havingValue = "enabled")
public class TrivyScanStatusPoller {

  private static final List<ScanStatus> ACTIVE_STATUSES =
      List.of(ScanStatus.PENDING, ScanStatus.QUEUED, ScanStatus.RUNNING);

  private final VulnerabilityScanRepository vulnerabilityScanRepository;
  private final VulnerabilityScanTxService scanTxService;
  private final ArtifactSbomService sbomService;
  private final TrivyScannerStatusClient statusClient;
  private final TrivyScannerClientProperties properties;

  @Scheduled(fixedDelayString = "${repsy.security.trivy.poll-interval-ms:3000}")
  public void pollActiveScans() {
    for (final var scan : this.vulnerabilityScanRepository.findAllByStatusIn(ACTIVE_STATUSES)) {
      this.pollScan(scan);
    }
  }

  /**
   * Polls one scan. Every step, giving up on a scan that ran too long included, is inside the same
   * try: a scan row that vanished (its repo was deleted, the foreign key is {@code on delete
   * cascade}) or a database error while recording must cost this scan one tick at most, never the
   * scans after it in {@link #pollActiveScans()}. {@code recordScanFailure} is an update by id, so
   * it does not throw for a vanished row, but nothing else it might throw may stop the loop.
   */
  private void pollScan(final VulnerabilityScan scan) {
    try {
      if (this.hasExceededMaxDuration(scan)) {
        this.scanTxService.recordScanFailure(scan.getId(), "Scan exceeded maximum duration");
        return;
      }

      final var status = this.statusClient.fetchStatus(scan.getId());
      this.applyStatus(scan, status);
    } catch (final ScanJobNotFoundException _) {
      this.handleJobNotFound(scan);
    } catch (final Exception exception) {
      log.debug("Failed to poll scan status for {}, will retry next tick", scan.getId(), exception);
    }
  }

  private void handleJobNotFound(final VulnerabilityScan scan) {
    if (scan.getStatus() == ScanStatus.PENDING) {
      log.debug("Scan {} not yet submitted to scanner, will retry next tick", scan.getId());
      return;
    }

    this.scanTxService.recordScanFailure(scan.getId(), "Scanner restarted, job lost, please retry");
  }

  private void applyStatus(final VulnerabilityScan scan, final ScanJobStatusResponse status) {

    switch (status.status()) {
      case COMPLETED -> this.recordCompleted(scan.getId(), status);
      case FAILED -> this.scanTxService.recordScanFailure(scan.getId(), status.errorMessage());
      case QUEUED -> this.applyQueued(scan);
      case RUNNING -> this.applyRunning(scan);
      case null, default ->
          throw new IllegalStateException("Unexpected scan job status: " + status.status());
    }
  }

  private void applyQueued(final VulnerabilityScan scan) {
    if (scan.getStatus() == ScanStatus.PENDING) {
      this.scanTxService.markQueued(scan.getId());
    }
  }

  private void applyRunning(final VulnerabilityScan scan) {
    if (scan.getStatus() != ScanStatus.RUNNING) {
      this.scanTxService.markRunning(scan.getId());
    }
  }

  private void recordCompleted(final UUID scanId, final ScanJobStatusResponse status) {

    final var result = status.result();

    if (result == null) {
      this.scanTxService.recordScanFailure(scanId, "Scanner reported completion without a result");
      return;
    }

    this.scanTxService.recordScanOutcome(scanId, result);

    final var sbom = status.sbom();

    if (sbom != null) {
      this.storeSbom(scanId, sbom);
    } else if (status.sbomError() != null) {
      log.info("Scan {} completed without an SBOM: {}", scanId, status.sbomError());
    }
  }

  // RPS-2814: the SBOM is extra; a failure to fetch or store it leaves the scan completed.
  private void storeSbom(final UUID scanId, final SbomInfo sbom) {
    try {
      if (!this.sbomService.keepsGeneratedSbom(scanId)) {
        log.debug("Not fetching the SBOM of scan {}: its repo has SBOMs off", scanId);
        return;
      }

      this.statusClient
          .fetchSbom(scanId, ArtifactSbomService::gzip)
          .ifPresentOrElse(
              document -> this.sbomService.storeGenerated(scanId, sbom, document),
              () -> log.warn("The scanner no longer has the SBOM of scan {}", scanId));
    } catch (final RuntimeException exception) {
      log.warn("Failed to store the SBOM of scan {}", scanId, exception);
    }
  }

  private boolean hasExceededMaxDuration(final VulnerabilityScan scan) {
    final var referenceTime =
        scan.getStartedAt() != null ? scan.getStartedAt() : scan.getCreatedAt();
    final var maxDuration = Duration.ofSeconds(this.properties.maxScanDurationSeconds());

    return Instant.now().isAfter(referenceTime.plus(maxDuration));
  }
}
