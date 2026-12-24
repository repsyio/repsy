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

import io.repsy.core.error_handling.exceptions.ItemAlreadyExistException;
import io.repsy.libs.storage.core.services.StorageStrategy;
import io.repsy.libs.storage.gateway.encryption.strategies.EncryptedStorageStrategy;
import io.repsy.os.config.async.MaintenanceTaskExecutorConfig;
import io.repsy.os.generated.model.StorageEncryptionState;
import io.repsy.os.generated.model.StorageMigrationInfo;
import io.repsy.os.generated.model.StorageMigrationUnavailableReason;
import io.repsy.os.shared.constants.ErrorConstants;
import io.repsy.os.shared.repo.entities.Repo;
import io.repsy.os.shared.repo.services.RepoTxService;
import io.repsy.os.shared.storage.configs.StorageEncryptionConfig;
import io.repsy.os.shared.storage.configs.StorageEncryptionProperties;
import io.repsy.os.shared.storage.configs.StorageMigrationProperties;
import io.repsy.os.shared.storage.entities.StorageMigration;
import io.repsy.os.shared.storage.entities.StorageMigrationProgress;
import io.repsy.os.shared.storage.keys.RepoKeyProvider;
import io.repsy.os.shared.storage.utils.StorageMigrationCopyUtils;
import io.repsy.os.shared.storage.utils.StorageMigrationReportUtils;
import io.repsy.protocols.shared.repo.dtos.RepoType;
import io.repsy.protocols.shared.storage.StorageMigrationTarget;
import io.repsy.protocols.shared.storage.StorageStrategyRegistry;
import java.time.Duration;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/**
 * The migration of an installation to encrypted storage (RPS-2970, epic RPS-2948): copies every
 * object of the current storage backend (the file system, or a plain S3 bucket), the trash
 * included, through the encryption to the backend named by {@code STORAGE_MIGRATION_TARGET}, which
 * a storage plugin provides ({@link StorageMigrationTarget}, {@code repsy-cloud}).
 *
 * <p>The installation keeps serving from its current backend until the switch, a change of {@code
 * STORAGE_BACKEND} and a restart. A run is resumable like a rekey (RPS-2952): its progress is kept
 * per repository in the database, with a cursor, and a run that a stop of the application
 * interrupted is taken up again once the application is ready. Each object is verified by the
 * SHA-256 of its plaintext before and after the copy ({@link StorageMigrationCopyUtils}).
 *
 * <p>The first run copies everything and the trash. Every later run is a sync: it copies what is
 * new or changed and deletes from the target what the source no longer has, so a run right before
 * the switch (from the panel, or with the {@code migrate-storage} command while the application is
 * stopped) brings the target up to date quickly.
 */
@Service
@Slf4j
public class StorageMigrationService implements DisposableBean {

  private final StorageMigrationTxService txService;
  private final StorageMasterKeyService storageMasterKeyService;
  private final RepoTxService repoTxService;
  private final StorageStrategyRegistry storageStrategyRegistry;
  private final ObjectProvider<RepoKeyProvider> repoKeyProvider;
  private final ObjectProvider<StorageMigrationTarget> targets;
  private final Executor executor;
  private final @Nullable String target;
  private final Duration trashRetention;
  private final boolean sourceEncrypted;

  /** The encrypted strategies of the target, built on first use. */
  private final AtomicReference<@Nullable StorageStrategyRegistry> encryptedTarget =
      new AtomicReference<>();

  /** The run that runs in this process now. */
  private final AtomicReference<@Nullable UUID> running = new AtomicReference<>();

  /** An ADMIN asked the running run to stop. */
  private final AtomicBoolean stopRequested = new AtomicBoolean();

  /** The application stops: a running run stops and is taken up again at the next start. */
  private final AtomicBoolean stopping = new AtomicBoolean();

  public StorageMigrationService(
      final StorageMigrationTxService txService,
      final StorageMasterKeyService storageMasterKeyService,
      final RepoTxService repoTxService,
      final StorageStrategyRegistry storageStrategyRegistry,
      final ObjectProvider<RepoKeyProvider> repoKeyProvider,
      final ObjectProvider<StorageMigrationTarget> targets,
      final StorageMigrationProperties migrationProperties,
      final StorageEncryptionProperties encryptionProperties,
      @Value("${os.app.storage.backend:file-system}") final String storageBackend,
      @Value(StorageEncryptionConfig.TRASH_RETENTION) final Duration trashRetention,
      @Qualifier(MaintenanceTaskExecutorConfig.BEAN_NAME) final Executor executor) {
    this.txService = txService;
    this.storageMasterKeyService = storageMasterKeyService;
    this.repoTxService = repoTxService;
    this.storageStrategyRegistry = storageStrategyRegistry;
    this.repoKeyProvider = repoKeyProvider;
    this.targets = targets;
    this.executor = executor;
    this.trashRetention = trashRetention;
    this.target = migrationProperties.hasTarget() ? migrationProperties.target() : null;
    this.sourceEncrypted =
        StorageEncryptionConfig.EnabledCondition.isOn(
            encryptionProperties.enabled(), storageBackend);
  }

  /** Lets a running run stop after its current object; it goes on at the next start. */
  @Override
  public void destroy() {
    this.stopping.set(true);
  }

  /** The migration: whether it can run here, and the newest run with its progress. */
  public StorageMigrationInfo getInfo() {
    final var reason = this.unavailableReason();
    final var info =
        new StorageMigrationInfo()
            .available(reason == null)
            .target(this.target)
            .unavailableReason(reason)
            .running(this.running.get() != null);

    this.txService
        .findNewest()
        .ifPresent(
            run ->
                info.migration(
                    StorageMigrationReportUtils.toRun(run, this.txService.findParts(run.getId()))));

    return info;
  }

  /**
   * Starts a run in the background: takes up the newest run if it did not end, or else starts a new
   * one, a full copy the first time and a sync afterwards.
   *
   * @throws ItemAlreadyExistException {@code storageMigrationUnavailable} (409) when the migration
   *     cannot run here, {@code storageMigrationRunning} when a run runs already
   */
  public StorageMigrationInfo start() {
    final var run = this.claim();

    try {
      this.executor.execute(() -> this.runClaimed(run));
    } catch (final RuntimeException e) {
      this.running.set(null);
      throw e;
    }

    return this.getInfo();
  }

  /**
   * Runs the migration on the calling thread until it ends, for the {@code migrate-storage}
   * command.
   */
  public StorageMigrationInfo runNow() {
    this.runClaimed(this.claim());

    return this.getInfo();
  }

  /**
   * Asks the running run to stop after its current object; it goes on when started again.
   *
   * @throws ItemAlreadyExistException {@code storageMigrationNotRunning} (409) when none runs
   */
  public StorageMigrationInfo stop() {
    final var id = this.running.get();

    if (id == null) {
      throw new ItemAlreadyExistException(ErrorConstants.STORAGE_MIGRATION_NOT_RUNNING);
    }

    this.stopRequested.set(true);
    this.txService.recordStop(id);

    return this.getInfo();
  }

  /** Takes up a run that a stop of the application interrupted, once the application is ready. */
  public void resumeInterrupted() {
    if (this.unavailableReason() != null || this.running.get() != null) {
      return;
    }

    this.txService
        .findNewest()
        .filter(run -> run.getState() == StorageMigration.State.RUNNING)
        .ifPresent(
            run -> {
              log.info("Taking up the storage migration {} a stop interrupted", run.getId());
              this.start();
            });
  }

  /** Claims the run to run in this process: the newest that did not end, or a new one. */
  private synchronized StorageMigration claim() {
    if (this.unavailableReason() != null) {
      throw new ItemAlreadyExistException(ErrorConstants.STORAGE_MIGRATION_UNAVAILABLE);
    }

    if (this.running.get() != null) {
      throw new ItemAlreadyExistException(ErrorConstants.STORAGE_MIGRATION_RUNNING);
    }

    final var newest = this.txService.findNewest();
    final StorageMigration run;

    if (newest.isPresent() && isUnfinished(newest.get())) {
      run = this.txService.resumeRun(newest.get().getId());
    } else {
      run = this.createRun(newest.isEmpty());
    }

    this.stopRequested.set(false);
    this.running.set(run.getId());

    return run;
  }

  private static boolean isUnfinished(final StorageMigration run) {
    return run.getState() == StorageMigration.State.RUNNING
        || run.getState() == StorageMigration.State.STOPPED;
  }

  private StorageMigration createRun(final boolean first) {
    final var repos = new ArrayList<Repo>();

    for (final var type : RepoType.values()) {
      repos.addAll(this.repoTxService.findReposByType(type));
    }

    final var mode = first ? StorageMigration.Mode.FULL : StorageMigration.Mode.SYNC;
    final var since = first ? null : this.txService.findSyncSince().orElse(null);

    return this.txService.createRun(requireTarget(this.target), mode, since, repos);
  }

  private void runClaimed(final StorageMigration run) {
    try {
      this.runParts(run);
    } finally {
      this.running.set(null);
    }
  }

  private void runParts(final StorageMigration run) {
    final var targetRegistry = this.encryptedTarget();
    boolean failed = false;

    try {
      for (final var part : this.txService.findParts(run.getId())) {
        if (this.isStopRequested()) {
          break;
        }

        failed |= this.runPart(run, part, targetRegistry);
      }
    } catch (final RuntimeException e) {
      log.warn(
          "The storage migration {} stopped and goes on when started again: {}",
          run.getId(),
          e.getMessage(),
          e);
      this.txService.finishRun(run.getId(), StorageMigration.State.STOPPED);
      return;
    }

    this.finish(run, failed);
  }

  private void finish(final StorageMigration run, final boolean failed) {
    if (this.stopping.get()) {
      // Left RUNNING: the next start takes it up.
      log.info("The storage migration {} stops with the application", run.getId());
    } else if (this.stopRequested.get()) {
      this.txService.finishRun(run.getId(), StorageMigration.State.STOPPED);
    } else {
      final var state = failed ? StorageMigration.State.FAILED : StorageMigration.State.COMPLETED;
      final var finished = this.txService.finishRun(run.getId(), state);
      log.info(
          "Storage migration {} {}: {}",
          run.getId(),
          state,
          StorageMigrationReportUtils.summary(this.txService.findParts(finished.getId())));
    }
  }

  /**
   * Copies one part.
   *
   * @return whether some of its objects failed
   */
  private boolean runPart(
      final StorageMigration run,
      final StorageMigrationProgress part,
      final StorageStrategyRegistry targetRegistry) {
    if (part.getState() == StorageMigrationProgress.State.DONE
        || part.getState() == StorageMigrationProgress.State.FAILED) {
      return part.getState() == StorageMigrationProgress.State.FAILED;
    }

    this.txService.markPartRunning(part.getId());

    final var tally = StorageMigrationReportUtils.tallyOf(part);
    final var saver = new ProgressSaver(part.getId());
    final var copy =
        new StorageMigrationCopyUtils.Copy(
            this.storageStrategyRegistry.get(part.getRepoType()),
            targetRegistry.get(part.getRepoType()),
            StorageMigrationReportUtils.repoNameOf(part),
            run.getMode() == StorageMigration.Mode.SYNC,
            run.getSince(),
            this::isStopRequested,
            saver::onObject);

    try {
      this.copyPart(part, copy, tally);
    } catch (final RuntimeException e) {
      tally.setError(String.valueOf(e.getMessage()));
      this.txService.saveProgress(part.getId(), tally, null);
      throw e;
    }

    if (this.isStopRequested()) {
      this.txService.saveProgress(part.getId(), tally, null);
      return false;
    }

    final var state =
        tally.getFailed() > 0
            ? StorageMigrationProgress.State.FAILED
            : StorageMigrationProgress.State.DONE;
    this.txService.saveProgress(part.getId(), tally, state);

    return state == StorageMigrationProgress.State.FAILED;
  }

  private void copyPart(
      final StorageMigrationProgress part,
      final StorageMigrationCopyUtils.Copy copy,
      final StorageMigrationCopyUtils.Tally tally) {
    if (part.getScope() == StorageMigrationProgress.Scope.TRASH) {
      StorageMigrationCopyUtils.copyTrash(copy, this.repoTxService::repoExists, tally);
      return;
    }

    final var repoId = part.getRepoId();

    if (repoId == null || !this.repoTxService.repoExists(repoId)) {
      // Deleted since the run started: nothing of it is needed after the switch.
      return;
    }

    for (final var root : RepoStorageRekeyService.roots(repoId)) {
      StorageMigrationCopyUtils.copyTree(copy, root, tally);
    }
  }

  private boolean isStopRequested() {
    return this.stopRequested.get() || this.stopping.get();
  }

  /** Why the migration cannot run here; null when it can. */
  private @Nullable StorageMigrationUnavailableReason unavailableReason() {
    if (this.target == null) {
      return StorageMigrationUnavailableReason.NOT_CONFIGURED;
    }

    if (this.sourceEncrypted) {
      return StorageMigrationUnavailableReason.ALREADY_ENCRYPTED;
    }

    if (this.findTarget().isEmpty()) {
      return StorageMigrationUnavailableReason.TARGET_NOT_PROVIDED;
    }

    return this.storageMasterKeyService.state() == StorageEncryptionState.ACTIVE
        ? null
        : StorageMigrationUnavailableReason.MASTER_KEY_NOT_READY;
  }

  private Optional<StorageMigrationTarget> findTarget() {
    return this.targets
        .orderedStream()
        .filter(candidate -> candidate.backend().equals(this.target))
        .findFirst();
  }

  /** The strategies of the target, each wrapped in the encryption. */
  private StorageStrategyRegistry encryptedTarget() {
    final var built = this.encryptedTarget.get();

    if (built != null) {
      return built;
    }

    final var keys = this.repoKeyProvider.getObject();
    final var strategies = new EnumMap<RepoType, StorageStrategy>(RepoType.class);

    for (final Map.Entry<RepoType, StorageStrategy> entry :
        this.findTarget().orElseThrow().registry().asMap().entrySet()) {
      strategies.put(
          entry.getKey(),
          new EncryptedStorageStrategy(entry.getValue(), keys, this.trashRetention));
    }

    final var registry = new StorageStrategyRegistry(strategies);
    this.encryptedTarget.compareAndSet(null, registry);

    return registry;
  }

  private static String requireTarget(final @Nullable String configured) {
    if (configured == null) {
      throw new ItemAlreadyExistException(ErrorConstants.STORAGE_MIGRATION_UNAVAILABLE);
    }

    return configured;
  }

  /** Saves the progress of a part every {@value RepoStorageRekeyService#PROGRESS_INTERVAL}. */
  private final class ProgressSaver {

    private final UUID partId;
    private final AtomicLong unsaved = new AtomicLong();

    ProgressSaver(final UUID partId) {
      this.partId = partId;
    }

    void onObject(final StorageMigrationCopyUtils.Tally tally) {
      if (this.unsaved.incrementAndGet() >= RepoStorageRekeyService.PROGRESS_INTERVAL) {
        this.unsaved.set(0);
        StorageMigrationService.this.txService.saveProgress(this.partId, tally, null);
      }
    }
  }
}
