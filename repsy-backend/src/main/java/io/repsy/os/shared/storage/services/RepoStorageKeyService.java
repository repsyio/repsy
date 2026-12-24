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
import io.repsy.libs.storage.gateway.encryption.strategies.EncryptedStorageStrategy;
import io.repsy.os.generated.model.RepoStorageKeyInfo;
import io.repsy.os.generated.model.RepoStorageRekeyInfo;
import io.repsy.os.generated.model.RepoStorageRekeyState;
import io.repsy.os.shared.constants.ErrorConstants;
import io.repsy.os.shared.repo.services.RepoTxService;
import io.repsy.os.shared.storage.entities.RepoStorageRekey;
import io.repsy.os.shared.storage.keys.RepoKeyProvider;
import io.repsy.protocols.shared.storage.StorageStrategyRegistry;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/**
 * The repository keys of the storage encryption seen from outside the storage (RPS-2952): their
 * state for the key page, and the crypto-shredding. A deleted repository keeps its keys for its
 * trash window, so what is in the trash stays readable; then the keys are deleted, and what is left
 * of its objects can no longer be decrypted. A soft delete never deletes a key.
 */
@Service
@Slf4j
public class RepoStorageKeyService {

  private final RepoStorageKeyTxService txService;
  private final StorageMasterKeyService storageMasterKeyService;
  private final RepoTxService repoTxService;
  private final StorageStrategyRegistry storageStrategyRegistry;
  private final ObjectProvider<RepoKeyProvider> repoKeyProvider;
  private final Duration trashRetention;

  public RepoStorageKeyService(
      final RepoStorageKeyTxService txService,
      final StorageMasterKeyService storageMasterKeyService,
      final RepoTxService repoTxService,
      final StorageStrategyRegistry storageStrategyRegistry,
      final ObjectProvider<RepoKeyProvider> repoKeyProvider,
      @Value("${os.app.storage.file-system.trash-retention:P7D}") final Duration trashRetention) {
    this.txService = txService;
    this.storageMasterKeyService = storageMasterKeyService;
    this.repoTxService = repoTxService;
    this.storageStrategyRegistry = storageStrategyRegistry;
    this.repoKeyProvider = repoKeyProvider;
    this.trashRetention = trashRetention;
  }

  /** The key of the repository and its newest rekey, for the key page. */
  public RepoStorageKeyInfo getInfo(final String repoName) {
    this.checkEnabled();

    final var repo = this.repoTxService.getRepoByName(repoName);
    final var info = new RepoStorageKeyInfo().repoName(repo.getName());

    this.txService
        .findCurrentKey(repo.getId())
        .ifPresent(key -> info.keyId(key.getId()).createdAt(key.getCreatedAt()));
    this.txService.findNewestRekey(repo.getId()).ifPresent(rekey -> info.rekey(toInfo(rekey)));

    return info;
  }

  /** Schedules the shredding of the keys of a repository that is being deleted. */
  public void scheduleShred(final UUID repoId) {
    this.txService.scheduleShred(repoId, Instant.now().plus(this.trashRetention));
  }

  /**
   * Shreds the keys whose time has come; a repository that still exists (its delete failed after
   * the shredding was scheduled) keeps them.
   *
   * @return the number of repositories whose keys were shredded
   */
  public int shredDueKeys(final Instant now) {
    int shredded = 0;

    for (final var repoId : this.txService.findReposToShred(now)) {
      if (this.repoTxService.repoExists(repoId)) {
        log.warn("Repository {} exists: its storage keys are not shredded", repoId);
        this.txService.scheduleShred(repoId, null);
      } else {
        this.shred(repoId);
        shredded++;
      }
    }

    return shredded;
  }

  private void shred(final UUID repoId) {
    this.eraseStorage(repoId);
    final var keyIds = this.txService.shredKeys(repoId);
    final var provider = this.repoKeyProvider.getIfAvailable();

    if (provider != null) {
      provider.endRekey(repoId);
    }

    keyIds.forEach(this::evictKey);
    log.info("Shredded the {} storage keys of deleted repository {}", keyIds.size(), repoId);
  }

  /**
   * Erases what the storage still holds of the deleted repository, its trash included (RPS-2979),
   * before its keys go: the trash of the encrypted storage finds its entries only with them. A
   * failure leaves the keys, and the next pass tries again.
   */
  private void eraseStorage(final UUID repoId) {
    final var roots = RepoStorageRekeyService.roots(repoId);

    this.storageStrategyRegistry.asMap().values().stream()
        .filter(EncryptedStorageStrategy.class::isInstance)
        .map(EncryptedStorageStrategy.class::cast)
        .forEach(strategy -> roots.forEach(strategy::eraseRepository));
  }

  /** Forgets a deleted key in every cache that holds it or what is derived from it. */
  public void evictKey(final UUID keyId) {
    final var provider = this.repoKeyProvider.getIfAvailable();

    if (provider != null) {
      provider.evictKey(keyId);
    }

    this.storageStrategyRegistry.asMap().values().stream()
        .filter(EncryptedStorageStrategy.class::isInstance)
        .map(EncryptedStorageStrategy.class::cast)
        .forEach(strategy -> strategy.evictKey(keyId));
  }

  void checkEnabled() {
    if (!this.storageMasterKeyService.isEnabled()) {
      throw new ItemAlreadyExistException(ErrorConstants.STORAGE_ENCRYPTION_DISABLED);
    }
  }

  private static RepoStorageRekeyInfo toInfo(final RepoStorageRekey rekey) {
    return new RepoStorageRekeyInfo()
        .state(RepoStorageRekeyState.fromValue(rekey.getState()))
        .previousKeyId(rekey.getPreviousKeyId())
        .newKeyId(rekey.getNewKeyId())
        .movedObjects(rekey.getMovedObjects())
        .startedAt(rekey.getStartedAt())
        .finishedAt(rekey.getFinishedAt());
  }
}
