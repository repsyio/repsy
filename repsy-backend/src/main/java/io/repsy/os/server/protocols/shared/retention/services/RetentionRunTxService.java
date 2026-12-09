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
package io.repsy.os.server.protocols.shared.retention.services;

import io.repsy.core.error_handling.exceptions.ItemNotFoundException;
import io.repsy.os.generated.model.RetentionRunItem;
import io.repsy.os.generated.model.RetentionRunVersionItem;
import io.repsy.os.server.protocols.shared.retention.dtos.RetentionVersion;
import io.repsy.os.server.protocols.shared.retention.entities.RetentionRun;
import io.repsy.os.server.protocols.shared.retention.entities.RetentionRunStatus;
import io.repsy.os.server.protocols.shared.retention.entities.RetentionRunVersion;
import io.repsy.os.server.protocols.shared.retention.repositories.RetentionRunRepository;
import io.repsy.os.server.protocols.shared.retention.repositories.RetentionRunVersionRepository;
import io.repsy.os.shared.audit.constants.AuditDetailKeys;
import io.repsy.os.shared.audit.dtos.AuditTarget;
import io.repsy.os.shared.audit.services.AuditEventService;
import io.repsy.protocols.shared.constants.ProtocolErrorCodes;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.apache.commons.lang3.StringUtils;
import org.jspecify.annotations.Nullable;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** The history of the retention runs (RPS-2802). Each write commits on its own. */
@Service
@Transactional(readOnly = true)
@RequiredArgsConstructor
public class RetentionRunTxService {

  private static final int MAX_ERROR_MESSAGE_LENGTH = 1024;
  private static final int MAX_PACKAGE_NAME_LENGTH = 512;
  private static final int MAX_VERSION_LENGTH = 255;

  private final RetentionRunRepository runRepository;
  private final RetentionRunVersionRepository runVersionRepository;
  private final AuditEventService auditEventService;

  @Transactional
  public UUID startRun(final UUID repoId, final boolean manual) {

    final var run = new RetentionRun();

    run.setRepoId(repoId);
    run.setManual(manual);
    run.setStatus(RetentionRunStatus.RUNNING);
    run.setStartedAt(Instant.now());

    return this.runRepository.save(run).getId();
  }

  /** Records a deleted version and adds it to the run's totals. */
  @Transactional
  public void recordDeleted(
      final UUID runId, final RetentionVersion version, final long freedBytes) {

    final var run = this.requireRun(runId);
    final var deleted = new RetentionRunVersion();

    deleted.setRunId(runId);
    deleted.setPackageName(StringUtils.left(version.packageName(), MAX_PACKAGE_NAME_LENGTH));
    deleted.setVersion(StringUtils.left(version.version(), MAX_VERSION_LENGTH));
    deleted.setFreedBytes(freedBytes);
    deleted.setDeletedAt(Instant.now());
    this.runVersionRepository.save(deleted);

    run.setDeletedVersions(run.getDeletedVersions() + 1);
    run.setFreedBytes(run.getFreedBytes() + freedBytes);
    this.runRepository.save(run);
  }

  /**
   * Adds bytes the run freed beyond its versions, such as the Docker manifests and layers a cleanup
   * releases after its tags (RPS-2808).
   */
  @Transactional
  public void addFreedBytes(final UUID runId, final long freedBytes) {

    if (freedBytes <= 0) {
      return;
    }

    final var run = this.requireRun(runId);

    run.setFreedBytes(run.getFreedBytes() + freedBytes);
    this.runRepository.save(run);
  }

  @Transactional
  public void recordFailed(final UUID runId) {

    final var run = this.requireRun(runId);

    run.setFailedVersions(run.getFailedVersions() + 1);
    this.runRepository.save(run);
  }

  /**
   * Ends the run. Its status follows from what it did unless {@code error} says it stopped: then it
   * is PARTIAL when something was deleted already, FAILED otherwise.
   *
   * <p>It records one audit event for the whole run (RPS-2847), {@code auditAction}, with its
   * counts and the bytes it freed; the versions it deleted stay in the run history, not one event
   * each.
   */
  @Transactional
  public RetentionRunStatus finishRun(
      final UUID runId,
      final @Nullable String error,
      final String auditAction,
      final String repoName) {

    final var run = this.requireRun(runId);

    final RetentionRunStatus status;
    if (run.getDeletedVersions() == 0 && (error != null || run.getFailedVersions() > 0)) {
      status = RetentionRunStatus.FAILED;
    } else if (error != null || run.getFailedVersions() > 0) {
      status = RetentionRunStatus.PARTIAL;
    } else {
      status = RetentionRunStatus.SUCCEEDED;
    }

    run.setStatus(status);
    run.setErrorMessage(StringUtils.left(error, MAX_ERROR_MESSAGE_LENGTH));
    run.setFinishedAt(Instant.now());
    this.runRepository.save(run);

    this.auditEventService.record(
        auditAction,
        AuditTarget.repo(run.getRepoId(), repoName),
        Map.of(
            AuditDetailKeys.STATUS, status.name(),
            AuditDetailKeys.MANUAL, run.isManual(),
            AuditDetailKeys.DELETED_VERSIONS, run.getDeletedVersions(),
            AuditDetailKeys.FAILED_VERSIONS, run.getFailedVersions(),
            AuditDetailKeys.FREED_BYTES, run.getFreedBytes()));

    return status;
  }

  public Page<RetentionRunItem> findRuns(final UUID repoId, final Pageable pageable) {

    return this.runRepository.findAllByRepoId(repoId, pageable).map(RetentionRunTxService::toItem);
  }

  /** The versions of a run of the repo; 404 {@code itemNotFound} for a run of another repo. */
  public Page<RetentionRunVersionItem> findRunVersions(
      final UUID repoId, final UUID runId, final Pageable pageable) {

    final var run =
        this.runRepository
            .findByIdAndRepoId(runId, repoId)
            .orElseThrow(() -> new ItemNotFoundException(ProtocolErrorCodes.ITEM_NOT_FOUND));

    return this.runVersionRepository
        .findAllByRunId(run.getId(), pageable)
        .map(RetentionRunTxService::toItem);
  }

  /** Deletes the runs, and their versions, started before the cutoff. */
  @Transactional
  public int purgeRunsStartedBefore(final Instant cutoff) {

    return this.runRepository.deleteAllStartedBefore(cutoff);
  }

  private RetentionRun requireRun(final UUID runId) {

    return this.runRepository
        .findById(runId)
        .orElseThrow(() -> new ItemNotFoundException(ProtocolErrorCodes.ITEM_NOT_FOUND));
  }

  private static RetentionRunItem toItem(final RetentionRun run) {

    return new RetentionRunItem()
        .id(run.getId())
        .manual(run.isManual())
        .status(RetentionRunItem.StatusEnum.valueOf(run.getStatus().name()))
        .deletedVersions(run.getDeletedVersions())
        .failedVersions(run.getFailedVersions())
        .freedBytes(run.getFreedBytes())
        .errorMessage(run.getErrorMessage())
        .startedAt(run.getStartedAt())
        .finishedAt(run.getFinishedAt());
  }

  private static RetentionRunVersionItem toItem(final RetentionRunVersion version) {

    return new RetentionRunVersionItem()
        .packageName(version.getPackageName())
        .version(version.getVersion())
        .freedBytes(version.getFreedBytes())
        .deletedAt(version.getDeletedAt());
  }
}
