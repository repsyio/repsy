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
import io.repsy.libs.storage.core.dtos.StoragePath;
import io.repsy.libs.storage.gateway.encryption.dtos.RepoKey;
import io.repsy.libs.storage.gateway.encryption.strategies.EncryptedStorageStrategy;
import io.repsy.os.config.async.MaintenanceTaskExecutorConfig;
import io.repsy.os.generated.model.RepoStorageKeyInfo;
import io.repsy.os.shared.constants.ErrorConstants;
import io.repsy.os.shared.repo.entities.Repo;
import io.repsy.os.shared.repo.services.RepoTxService;
import io.repsy.os.shared.storage.entities.RepoStorageKey;
import io.repsy.os.shared.storage.entities.RepoStorageRekey;
import io.repsy.os.shared.storage.keys.KeyWrapper;
import io.repsy.os.shared.storage.keys.RepoKeyProvider;
import io.repsy.protocols.shared.storage.StorageStrategyRegistry;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;

/**
 * The rekey of a repository (RPS-2952), for a master key and a database that leaked together: the
 * repository gets a new key, and its objects are encrypted again with it in the background, content
 * and names. The path names are the one thing a master key rotation never changes (RPS-2967); a
 * rekey has to, because the names are encrypted with a key derived from the repository key.
 *
 * <p>An object is moved by a copy to its new name, then a delete of the old one ({@link
 * EncryptedStorageStrategy#moveToCurrentNames}). Reads go on meanwhile: the storage looks for an
 * object under both names, and the object header names the key its content was written with. The
 * objects still to move are the ones under the old names, so the database keeps only the state and
 * a count: a rekey in {@code RUNNING} is taken up again at startup, and every hour, and continues
 * where the storage says it stands. Once a pass moves nothing, the old directories are deleted and
 * then the previous key, so nothing it encrypted can be read any more.
 */
@Service
@Slf4j
public class RepoStorageRekeyService implements SmartInitializingSingleton, DisposableBean {

  /** How many moved objects are counted in memory before the count is saved. */
  static final long PROGRESS_INTERVAL = 100;

  /**
   * The direct paths of a repository: its SBOM files ({@code ArtifactSbomService.SBOM_DIRECTORY}),
   * whose names are encrypted with the repository's path key too.
   */
  static final String SBOM_ROOT = "sbom/";

  private static final SecureRandom RANDOM = new SecureRandom();

  private final RepoStorageKeyTxService txService;
  private final RepoStorageKeyService repoStorageKeyService;
  private final StorageMasterKeyService storageMasterKeyService;
  private final RepoTxService repoTxService;
  private final StorageStrategyRegistry storageStrategyRegistry;
  private final ObjectProvider<RepoKeyProvider> repoKeyProvider;
  private final Executor executor;

  /** The repositories whose rekey runs in this process now. */
  private final Set<UUID> running = ConcurrentHashMap.newKeySet();

  private final AtomicBoolean stopping = new AtomicBoolean();

  public RepoStorageRekeyService(
      final RepoStorageKeyTxService txService,
      final RepoStorageKeyService repoStorageKeyService,
      final StorageMasterKeyService storageMasterKeyService,
      final RepoTxService repoTxService,
      final StorageStrategyRegistry storageStrategyRegistry,
      final ObjectProvider<RepoKeyProvider> repoKeyProvider,
      @Qualifier(MaintenanceTaskExecutorConfig.BEAN_NAME) final Executor executor) {
    this.txService = txService;
    this.repoStorageKeyService = repoStorageKeyService;
    this.storageMasterKeyService = storageMasterKeyService;
    this.repoTxService = repoTxService;
    this.storageStrategyRegistry = storageStrategyRegistry;
    this.repoKeyProvider = repoKeyProvider;
    this.executor = executor;
  }

  /**
   * Marks the repositories of the rekeys a stop interrupted as rekeyed, before any request is
   * served: their objects are under two names until the rekey goes on.
   */
  @Override
  public void afterSingletonsInstantiated() {
    final var provider = this.repoKeyProvider.getIfAvailable();

    if (provider == null) {
      return;
    }

    for (final var rekey : this.txService.findRunningRekeys()) {
      provider.beginRekey(rekey.getRepoId(), rekey.getPreviousKeyId());
    }
  }

  /** Lets a running rekey stop after its current object; it goes on at the next start. */
  @Override
  public void destroy() {
    this.stopping.set(true);
  }

  /**
   * Starts the rekey of the repository: a new key, which encrypts what is written from now on, and
   * the move of its objects in the background.
   */
  public RepoStorageKeyInfo startRekey(final String repoName) {
    this.repoStorageKeyService.checkEnabled();

    final var repo = this.repoTxService.getRepoByName(repoName);
    final var rekey = this.begin(repo.getId(), repo.getName());
    this.submit(rekey);

    return this.repoStorageKeyService.getInfo(repo.getName());
  }

  /** Takes up the rekeys in {@code RUNNING} that do not run in this process now. */
  public void resumeRekeys() {
    if (this.repoKeyProvider.getIfAvailable() == null) {
      return;
    }

    this.txService.findRunningRekeys().forEach(this::submit);
  }

  private synchronized RepoStorageRekey begin(final UUID repoId, final String repoName) {
    final var provider = this.requireProvider();

    if (provider.isRekeyed(repoId)) {
      throw new ItemAlreadyExistException(ErrorConstants.STORAGE_REKEY_RUNNING);
    }

    final var previous =
        this.txService
            .findCurrentKey(repoId)
            .orElseThrow(
                () -> new ItemAlreadyExistException(ErrorConstants.STORAGE_REPO_KEY_MISSING));

    // Rekeyed before the new key exists: whichever key is current, its objects are found.
    provider.beginRekey(repoId, previous.getId());

    try {
      final var rekey =
          this.storageMasterKeyService.withWrapper(
              wrapper -> this.storeNewKey(previous, repoName, wrapper));
      provider.evictCurrentKey(repoId);
      log.info("Rekey of repository {} started", repoName);

      return rekey;
    } catch (final RuntimeException e) {
      provider.endRekey(repoId);
      throw e;
    }
  }

  private RepoStorageRekey storeNewKey(
      final RepoStorageKey previous, final String repoName, final KeyWrapper wrapper) {
    final var bytes = new byte[RepoKey.KEY_LENGTH];
    RANDOM.nextBytes(bytes);

    try {
      return this.txService.startRekey(previous, repoName, wrapper.wrap(bytes), wrapper.keyId());
    } finally {
      Arrays.fill(bytes, (byte) 0);
    }
  }

  private void submit(final RepoStorageRekey rekey) {
    if (!this.running.add(rekey.getRepoId())) {
      return;
    }

    try {
      this.executor.execute(
          () -> {
            try {
              this.run(rekey);
            } finally {
              this.running.remove(rekey.getRepoId());
            }
          });
    } catch (final RuntimeException e) {
      this.running.remove(rekey.getRepoId());
      throw e;
    }
  }

  private void run(final RepoStorageRekey rekey) {
    try {
      this.requireProvider().beginRekey(rekey.getRepoId(), rekey.getPreviousKeyId());

      if (this.repoTxService.repoExists(rekey.getRepoId())) {
        this.moveObjects(rekey, this.repoTxService.requireRepo(rekey.getRepoId()));
      } else {
        // The repository was deleted: its keys wait for the end of its trash window.
        this.finish(rekey, null);
      }
    } catch (final RuntimeException e) {
      log.warn(
          "The rekey of repository {} stopped and is taken up again later: {}",
          rekey.getRepoId(),
          e.getMessage(),
          e);
    }
  }

  private void moveObjects(final RepoStorageRekey rekey, final Repo repo) {
    final var strategy = this.findStrategy(repo);

    if (strategy.isEmpty()) {
      log.warn("Repository {} has no encrypted storage: its rekey waits", repo.getName());
      return;
    }

    final var progress = new Progress(rekey.getId());
    final var roots = roots(repo.getId());

    for (final var root : roots) {
      this.moveAll(strategy.get(), repo.getName(), root, progress);
    }

    progress.save();

    if (!this.stopping.get()) {
      roots.forEach(strategy.get()::deletePreviousNames);
      this.finish(rekey, repo.getName());
    }
  }

  private void moveAll(
      final EncryptedStorageStrategy strategy,
      final String repoName,
      final StoragePath root,
      final Progress progress) {
    long moved;

    do {
      moved = strategy.moveToCurrentNames(repoName, root, this.stopping::get, progress::onMoved);
    } while (moved > 0 && !this.stopping.get());
  }

  private void finish(final RepoStorageRekey rekey, final @Nullable String repoName) {
    final var finished = this.txService.finishRekey(rekey.getId(), repoName);
    this.requireProvider().endRekey(rekey.getRepoId());

    if (repoName != null) {
      this.repoStorageKeyService.evictKey(rekey.getPreviousKeyId());
    }

    log.info(
        "Rekey of repository {} finished: {} objects moved",
        rekey.getRepoId(),
        finished.getMovedObjects());
  }

  private Optional<EncryptedStorageStrategy> findStrategy(final Repo repo) {
    final var type = repo.getType();

    return type != null
            && this.storageStrategyRegistry.get(type) instanceof final EncryptedStorageStrategy s
        ? Optional.of(s)
        : Optional.empty();
  }

  private RepoKeyProvider requireProvider() {
    final var provider = this.repoKeyProvider.getIfAvailable();

    if (provider == null) {
      throw new ItemAlreadyExistException(ErrorConstants.STORAGE_ENCRYPTION_DISABLED);
    }

    return provider;
  }

  /**
   * The roots of what the repository stores: its directory and its direct paths, each as a
   * directory. The trailing slash matters on an object store: a listing of {@code <repoId>} without
   * it answers the one prefix {@code <repoId>/}, which the walk skips as the directory itself, so a
   * rekey on the repsy-cloud backend moved nothing (RPS-2984).
   */
  static List<StoragePath> roots(final UUID repoId) {
    return List.of(StoragePath.of(repoId, "/"), StoragePath.ofPath(SBOM_ROOT + repoId + "/"));
  }

  /** The count of moved objects of one rekey, saved every {@value #PROGRESS_INTERVAL}. */
  private final class Progress {

    private final UUID rekeyId;
    private final AtomicLong unsaved = new AtomicLong();

    Progress(final UUID rekeyId) {
      this.rekeyId = rekeyId;
    }

    void onMoved() {
      if (this.unsaved.incrementAndGet() >= PROGRESS_INTERVAL) {
        this.save();
      }
    }

    void save() {
      final long count = this.unsaved.getAndSet(0);

      if (count > 0) {
        RepoStorageRekeyService.this.txService.addMovedObjects(this.rekeyId, count);
      }
    }
  }
}
