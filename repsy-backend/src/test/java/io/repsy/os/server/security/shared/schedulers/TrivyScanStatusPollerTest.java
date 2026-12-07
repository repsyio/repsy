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

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import io.repsy.libs.scanner.dtos.SbomInfo;
import io.repsy.libs.scanner.dtos.ScanOutcome;
import io.repsy.libs.scanner.trivy.ScanJobNotFoundException;
import io.repsy.libs.scanner.trivy.ScanJobStatus;
import io.repsy.libs.scanner.trivy.ScanJobStatusResponse;
import io.repsy.libs.scanner.trivy.TrivyScannerClientProperties;
import io.repsy.libs.scanner.trivy.TrivyScannerStatusClient;
import io.repsy.os.server.security.scan.dtos.ScanStatus;
import io.repsy.os.server.security.scan.entities.VulnerabilityScan;
import io.repsy.os.server.security.scan.repositories.VulnerabilityScanRepository;
import io.repsy.os.server.security.scan.sbom.services.ArtifactSbomService;
import io.repsy.os.server.security.scan.services.VulnerabilityScanTxService;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;

class TrivyScanStatusPollerTest {

  private static final long MAX_SCAN_DURATION_SECONDS = 600;

  private VulnerabilityScanRepository repository;
  private VulnerabilityScanTxService txService;
  private TrivyScannerStatusClient statusClient;
  private ArtifactSbomService sbomService;
  private TrivyScanStatusPoller poller;

  @BeforeEach
  void setUp() {
    this.repository = mock(VulnerabilityScanRepository.class);
    this.txService = mock(VulnerabilityScanTxService.class);
    this.statusClient = mock(TrivyScannerStatusClient.class);
    this.sbomService = mock(ArtifactSbomService.class);
    when(this.sbomService.keepsGeneratedSbom(any())).thenReturn(true);
    this.poller =
        new TrivyScanStatusPoller(
            this.repository,
            this.txService,
            this.sbomService,
            this.statusClient,
            new TrivyScannerClientProperties(
                "http://scanner",
                "key",
                5,
                3000,
                MAX_SCAN_DURATION_SECONDS,
                3,
                15,
                60,
                TrivyScannerClientProperties.DEFAULT_SUPPORTED_REPO_TYPES));
  }

  @Test
  void completedShouldRecordTheOutcome() {

    final var scan = this.activeScan(ScanStatus.RUNNING);
    final var outcome = new ScanOutcome(List.of(), "0.1");
    this.scannerReports(scan, ScanJobStatus.COMPLETED, outcome, null);

    this.poller.pollActiveScans();

    verify(this.txService).recordScanOutcome(scan.getId(), outcome);
  }

  @Test
  void completedWithoutAResultShouldRecordAFailure() {

    final var scan = this.activeScan(ScanStatus.RUNNING);
    this.scannerReports(scan, ScanJobStatus.COMPLETED, null, null);

    this.poller.pollActiveScans();

    verify(this.txService)
        .recordScanFailure(scan.getId(), "Scanner reported completion without a result");
  }

  @Test
  void failedShouldRecordTheScannerErrorMessage() {

    final var scan = this.activeScan(ScanStatus.RUNNING);
    this.scannerReports(scan, ScanJobStatus.FAILED, null, "image not found");

    this.poller.pollActiveScans();

    verify(this.txService).recordScanFailure(scan.getId(), "image not found");
  }

  @Test
  void queuedShouldMarkAPendingScanQueued() {

    final var scan = this.activeScan(ScanStatus.PENDING);
    this.scannerReports(scan, ScanJobStatus.QUEUED, null, null);

    this.poller.pollActiveScans();

    verify(this.txService).markQueued(scan.getId());
  }

  @Test
  void queuedShouldLeaveAScanThatIsAlreadyQueuedAlone() {

    final var scan = this.activeScan(ScanStatus.QUEUED);
    this.scannerReports(scan, ScanJobStatus.QUEUED, null, null);

    this.poller.pollActiveScans();

    verifyNoInteractions(this.txService);
  }

  @Test
  void runningShouldMarkAQueuedScanRunning() {

    final var scan = this.activeScan(ScanStatus.QUEUED);
    this.scannerReports(scan, ScanJobStatus.RUNNING, null, null);

    this.poller.pollActiveScans();

    verify(this.txService).markRunning(scan.getId());
  }

  @Test
  void runningShouldLeaveAScanThatIsAlreadyRunningAlone() {

    final var scan = this.activeScan(ScanStatus.RUNNING);
    this.scannerReports(scan, ScanJobStatus.RUNNING, null, null);

    this.poller.pollActiveScans();

    verifyNoInteractions(this.txService);
  }

  @Test
  void aMissingStatusShouldChangeNothingAndBeRetriedOnTheNextTick() {

    final var scan = this.activeScan(ScanStatus.RUNNING);
    this.scannerReports(scan, null, null, null);

    this.poller.pollActiveScans();

    verifyNoInteractions(this.txService);
  }

  @Test
  void aScannerErrorShouldChangeNothingAndBeRetriedOnTheNextTick() {

    final var scan = this.activeScan(ScanStatus.RUNNING);
    when(this.statusClient.fetchStatus(scan.getId())).thenThrow(new IllegalStateException("down"));

    this.poller.pollActiveScans();

    verifyNoInteractions(this.txService);
  }

  @Test
  void aJobTheScannerDoesNotKnowYetShouldBeWaitedForWhileThePendingScanIsNotSubmitted() {

    final var scan = this.activeScan(ScanStatus.PENDING);
    when(this.statusClient.fetchStatus(scan.getId()))
        .thenThrow(new ScanJobNotFoundException(scan.getId()));

    this.poller.pollActiveScans();

    verifyNoInteractions(this.txService);
  }

  @Test
  void aJobTheScannerHasLostShouldFailAScanThatWasAlreadySubmitted() {

    final var scan = this.activeScan(ScanStatus.RUNNING);
    when(this.statusClient.fetchStatus(scan.getId()))
        .thenThrow(new ScanJobNotFoundException(scan.getId()));

    this.poller.pollActiveScans();

    verify(this.txService)
        .recordScanFailure(scan.getId(), "Scanner restarted, job lost, please retry");
  }

  @Test
  void aScanOverTheMaximumDurationShouldFailWithoutAskingTheScanner() {

    final var scan = this.activeScan(ScanStatus.RUNNING);
    scan.setStartedAt(Instant.now().minusSeconds(MAX_SCAN_DURATION_SECONDS + 1));

    this.poller.pollActiveScans();

    verify(this.txService).recordScanFailure(scan.getId(), "Scan exceeded maximum duration");
    verify(this.statusClient, never()).fetchStatus(any());
    verifyNoMoreInteractions(this.txService);
  }

  @Test
  void aScanOverTheMaximumDurationWhoseRowIsGoneShouldNotStopThePollOfTheScansAfterIt() {

    final var vanished = new VulnerabilityScan();
    vanished.setId(UUID.randomUUID());
    vanished.setStatus(ScanStatus.RUNNING);
    vanished.setCreatedAt(Instant.now());
    vanished.setStartedAt(Instant.now().minusSeconds(MAX_SCAN_DURATION_SECONDS + 1));
    final var healthy = new VulnerabilityScan();
    healthy.setId(UUID.randomUUID());
    healthy.setStatus(ScanStatus.QUEUED);
    healthy.setCreatedAt(Instant.now());
    when(this.repository.findAllByStatusIn(any())).thenReturn(List.of(vanished, healthy));
    doThrow(new DataIntegrityViolationException("scan row gone"))
        .when(this.txService)
        .recordScanFailure(vanished.getId(), "Scan exceeded maximum duration");
    this.scannerReports(healthy, ScanJobStatus.RUNNING, null, null);

    assertThatCode(this.poller::pollActiveScans).doesNotThrowAnyException();

    verify(this.txService).markRunning(healthy.getId());
  }

  private static final SbomInfo SBOM = new SbomInfo("cyclonedx", "1.6", 2, 10, "abc");

  private void scannerReportsSbom(
      final VulnerabilityScan scan, final SbomInfo sbom, final String sbomError) {
    when(this.statusClient.fetchStatus(scan.getId()))
        .thenReturn(
            new ScanJobStatusResponse(
                scan.getId(),
                ScanJobStatus.COMPLETED,
                new ScanOutcome(List.of(), "0.1"),
                null,
                sbom,
                sbomError));
  }

  @Test
  void completedWithAnSbomStoresTheFetchedDocument() {
    final var scan = this.activeScan(ScanStatus.RUNNING);
    final var document = new byte[] {1, 2};
    this.scannerReportsSbom(scan, SBOM, null);
    when(this.statusClient.fetchSbom(eq(scan.getId()), any())).thenReturn(Optional.of(document));

    this.poller.pollActiveScans();

    verify(this.sbomService).storeGenerated(scan.getId(), SBOM, document);
  }

  @Test
  void completedWithAnSbomTheScannerNoLongerHasStoresNothing() {
    final var scan = this.activeScan(ScanStatus.RUNNING);
    this.scannerReportsSbom(scan, SBOM, null);
    when(this.statusClient.fetchSbom(eq(scan.getId()), any())).thenReturn(Optional.empty());

    this.poller.pollActiveScans();

    verify(this.txService).recordScanOutcome(eq(scan.getId()), any());
    verify(this.sbomService, never()).storeGenerated(any(), any(), any());
  }

  @Test
  void completedWithAnSbomOfARepoWithSbomsOffFetchesNothing() {
    final var scan = this.activeScan(ScanStatus.RUNNING);
    this.scannerReportsSbom(scan, SBOM, null);
    when(this.sbomService.keepsGeneratedSbom(scan.getId())).thenReturn(false);

    this.poller.pollActiveScans();

    verify(this.txService).recordScanOutcome(eq(scan.getId()), any());
    verify(this.statusClient, never()).fetchSbom(any(), any());
    verify(this.sbomService, never()).storeGenerated(any(), any(), any());
  }

  @Test
  void aFailedSbomFetchLeavesTheScanCompleted() {
    final var scan = this.activeScan(ScanStatus.RUNNING);
    this.scannerReportsSbom(scan, SBOM, null);
    when(this.statusClient.fetchSbom(eq(scan.getId()), any()))
        .thenThrow(new IllegalStateException("Scanner SBOM fetch failed: 409"));

    assertThatCode(() -> this.poller.pollActiveScans()).doesNotThrowAnyException();

    verify(this.txService).recordScanOutcome(eq(scan.getId()), any());
    verify(this.txService, never()).recordScanFailure(any(), any());
  }

  @Test
  void completedWithAnSbomErrorFetchesNothing() {
    final var scan = this.activeScan(ScanStatus.RUNNING);
    this.scannerReportsSbom(scan, null, "sbomTooLarge");

    this.poller.pollActiveScans();

    verify(this.statusClient, never()).fetchSbom(any(), any());
    verifyNoInteractions(this.sbomService);
  }

  private VulnerabilityScan activeScan(final ScanStatus status) {
    final var scan = new VulnerabilityScan();
    scan.setId(UUID.randomUUID());
    scan.setStatus(status);
    scan.setCreatedAt(Instant.now());
    when(this.repository.findAllByStatusIn(any())).thenReturn(List.of(scan));

    return scan;
  }

  private void scannerReports(
      final VulnerabilityScan scan,
      final ScanJobStatus status,
      final ScanOutcome result,
      final String errorMessage) {
    when(this.statusClient.fetchStatus(scan.getId()))
        .thenReturn(
            new ScanJobStatusResponse(scan.getId(), status, result, errorMessage, null, null));
  }
}
