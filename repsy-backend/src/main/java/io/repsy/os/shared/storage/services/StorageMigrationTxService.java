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
package io.repsy.os.shared.storage.services;

import io.repsy.os.shared.audit.constants.AuditActions;
import io.repsy.os.shared.audit.constants.AuditDetailKeys;
import io.repsy.os.shared.audit.constants.AuditTargetTypes;
import io.repsy.os.shared.audit.dtos.AuditActor;
import io.repsy.os.shared.audit.dtos.AuditTarget;
import io.repsy.os.shared.audit.services.AuditEventService;
import io.repsy.os.shared.repo.entities.Repo;
import io.repsy.os.shared.storage.entities.StorageMigration;
import io.repsy.os.shared.storage.entities.StorageMigrationProgress;
import io.repsy.os.shared.storage.repositories.StorageMigrationProgressRepository;
import io.repsy.os.shared.storage.repositories.StorageMigrationRepository;
import io.repsy.os.shared.storage.utils.StorageMigrationCopyUtils;
import io.repsy.protocols.shared.repo.dtos.RepoType;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The persistence of the migration to encrypted storage (RPS-2970): its runs, the progress of each
 * repository and trash, and the audit events, each in the transaction that makes the change.
 */
@Service
@RequiredArgsConstructor
public class StorageMigrationTxService {

  private final StorageMigrationRepository migrationRepository;
  private final StorageMigrationProgressRepository progressRepository;
  private final AuditEventService auditEventService;

  @Transactional(readOnly = true)
  public Optional<StorageMigration> findNewest() {
    return this.migrationRepository.findFirstByOrderByStartedAtDescIdDesc();
  }

  @Transactional(readOnly = true)
  public List<StorageMigrationProgress> findParts(final UUID migrationId) {
    return this.progressRepository.findAllByMigrationIdOrderByScopeDescRepoTypeAscRepoNameAscIdAsc(
        migrationId);
  }

  /**
   * Where a sync copies from: an object the source wrote after this may differ from its copy. Every
   * object a run copied was copied after the start of that run, and the last completed run saw
   * every object, so the start of the last completed run is safe, or else that of the first run.
   */
  @Transactional(readOnly = true)
  public Optional<Instant> findSyncSince() {
    return this.migrationRepository
        .findFirstByStateOrderByStartedAtDescIdDesc(StorageMigration.State.COMPLETED)
        .or(this.migrationRepository::findFirstByOrderByStartedAtAscIdAsc)
        .map(StorageMigration::getStartedAt);
  }

  /**
   * Creates a run with a part per repository, and per repository type for its trash on a full run.
   */
  @Transactional
  public StorageMigration createRun(
      final String target,
      final StorageMigration.Mode mode,
      final @Nullable Instant since,
      final List<Repo> repos) {
    final var run = new StorageMigration();
    run.setTarget(target);
    run.setMode(mode);
    run.setState(StorageMigration.State.RUNNING);
    run.setSince(since);
    run.setStartedAt(Instant.now());

    final var saved = this.migrationRepository.saveAndFlush(run);

    if (mode == StorageMigration.Mode.FULL) {
      for (final var type : RepoType.values()) {
        this.progressRepository.save(newPart(saved.getId(), type, null, null));
      }
    }

    for (final var repo : repos) {
      final var type = repo.getType();

      if (type != null) {
        this.progressRepository.save(newPart(saved.getId(), type, repo.getId(), repo.getName()));
      }
    }

    this.progressRepository.flush();
    this.recordStart(saved);

    return saved;
  }

  /** Takes up a run an ADMIN stopped, or one a stop of the application interrupted. */
  @Transactional
  public StorageMigration resumeRun(final UUID migrationId) {
    final var run = this.migrationRepository.findById(migrationId).orElseThrow();

    if (run.getState() != StorageMigration.State.RUNNING) {
      run.setState(StorageMigration.State.RUNNING);
      run.setFinishedAt(null);
      this.recordStart(run);
    }

    return this.migrationRepository.saveAndFlush(run);
  }

  private void recordStart(final StorageMigration run) {
    this.auditEventService.record(
        AuditActions.STORAGE_MIGRATION_START,
        targetOf(run),
        Map.of(
            AuditDetailKeys.TO,
            run.getTarget(),
            AuditDetailKeys.METHOD,
            run.getMode().name().toLowerCase(Locale.ROOT)));
  }

  @Transactional
  public void recordStop(final UUID migrationId) {
    this.migrationRepository
        .findById(migrationId)
        .ifPresent(
            run ->
                this.auditEventService.record(AuditActions.STORAGE_MIGRATION_STOP, targetOf(run)));
  }

  @Transactional
  public void markPartRunning(final UUID partId) {
    final var part = this.progressRepository.findById(partId).orElseThrow();

    if (part.getStartedAt() == null) {
      part.setStartedAt(Instant.now());
    }

    part.setState(StorageMigrationProgress.State.RUNNING);
    this.progressRepository.saveAndFlush(part);
  }

  /** Saves the cursor and the counts of a part, and its state when it ended. */
  @Transactional
  public void saveProgress(
      final UUID partId,
      final StorageMigrationCopyUtils.Tally tally,
      final StorageMigrationProgress.@Nullable State finished) {
    final var part = this.progressRepository.findById(partId).orElseThrow();
    part.setLastPath(tally.getLastPath());
    part.setCopiedObjects(tally.getCopied());
    part.setCopiedBytes(tally.getCopiedBytes());
    part.setUnchangedObjects(tally.getUnchanged());
    part.setDeletedObjects(tally.getDeleted());
    part.setSkippedObjects(tally.getSkipped());
    part.setFailedObjects(tally.getFailed());

    final var error = tally.getError();

    if (error != null) {
      part.setError(error);
    }

    if (finished != null) {
      part.setState(finished);
      part.setFinishedAt(Instant.now());
    }

    this.progressRepository.saveAndFlush(part);
  }

  /**
   * Ends a run: {@code COMPLETED}, {@code FAILED} or {@code STOPPED}. A completed or failed run is
   * recorded in the audit log with the objects it copied.
   */
  @Transactional
  public StorageMigration finishRun(final UUID migrationId, final StorageMigration.State state) {
    final var run = this.migrationRepository.findById(migrationId).orElseThrow();
    run.setState(state);
    run.setFinishedAt(Instant.now());

    final var saved = this.migrationRepository.saveAndFlush(run);

    if (state != StorageMigration.State.STOPPED) {
      final long copied =
          this.progressRepository
              .findAllByMigrationIdOrderByScopeDescRepoTypeAscRepoNameAscIdAsc(migrationId)
              .stream()
              .mapToLong(StorageMigrationProgress::getCopiedObjects)
              .sum();
      this.auditEventService.recordAs(
          AuditActor.system(),
          AuditActions.STORAGE_MIGRATION_FINISH,
          targetOf(saved),
          Map.of(AuditDetailKeys.STATUS, state.name(), AuditDetailKeys.COUNT, copied));
    }

    return saved;
  }

  private static AuditTarget targetOf(final StorageMigration run) {
    return AuditTarget.of(AuditTargetTypes.STORAGE_MIGRATION, run.getId().toString());
  }

  private static StorageMigrationProgress newPart(
      final UUID migrationId,
      final RepoType type,
      final @Nullable UUID repoId,
      final @Nullable String repoName) {
    final var part = new StorageMigrationProgress();
    part.setMigrationId(migrationId);
    part.setScope(
        repoId == null
            ? StorageMigrationProgress.Scope.TRASH
            : StorageMigrationProgress.Scope.REPO);
    part.setRepoType(type);
    part.setRepoId(repoId);
    part.setRepoName(repoName);
    part.setState(StorageMigrationProgress.State.PENDING);

    return part;
  }
}
