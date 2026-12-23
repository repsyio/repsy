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
package io.repsy.os.shared.storage.keys;

import io.repsy.libs.storage.gateway.encryption.dtos.RepoKey;
import io.repsy.libs.storage.gateway.encryption.keys.AbstractRepoKeyProvider;
import io.repsy.os.shared.storage.entities.RepoStorageKey;
import io.repsy.os.shared.storage.services.RepoStorageKeyTxService;
import io.repsy.os.shared.storage.services.StorageMasterKeyService;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The repository data keys of the storage encryption (RPS-2950), kept in the {@code
 * repo_storage_key} table wrapped by the master key (RPS-2951) through the {@link KeyWrapper} of
 * {@link StorageMasterKeyService}. The path key of RPS-2967 is derived from the repository key by
 * the storage library. While the master key is not set up, every lookup throws {@link
 * io.repsy.os.shared.storage.exceptions.StorageEncryptionNotReadyException}, so nothing is read or
 * written.
 *
 * <p>Keys are wrapped and unwrapped under the read lock of a master key rotation (RPS-2952). While
 * a repository is rekeyed, its previous key is the {@linkplain #findPreviousPathKey previous path
 * key}: the storage looks for its objects under the names of both keys.
 */
public class RepoKeyProvider extends AbstractRepoKeyProvider {

  private static final SecureRandom RANDOM = new SecureRandom();

  private final RepoStorageKeyTxService repoStorageKeyTxService;
  private final StorageMasterKeyService storageMasterKeyService;

  /** The previous key of each repository a rekey runs for, by repository id. */
  private final Map<UUID, UUID> previousKeyIds = new ConcurrentHashMap<>();

  public RepoKeyProvider(
      final RepoStorageKeyTxService repoStorageKeyTxService,
      final StorageMasterKeyService storageMasterKeyService) {
    this.repoStorageKeyTxService = repoStorageKeyTxService;
    this.storageMasterKeyService = storageMasterKeyService;
  }

  @Override
  public Optional<RepoKey> findPreviousPathKey(final UUID repoId) {
    return Optional.ofNullable(this.previousKeyIds.get(repoId)).map(this::getKey);
  }

  /**
   * Marks the repository as rekeyed (RPS-2952), before its new key is stored: from then on its
   * objects are looked for under the names of {@code previousKeyId} too.
   */
  public void beginRekey(final UUID repoId, final UUID previousKeyId) {
    this.previousKeyIds.put(repoId, previousKeyId);
  }

  /** Ends the rekey of the repository: its objects all have the names of its current key. */
  public void endRekey(final UUID repoId) {
    this.previousKeyIds.remove(repoId);
  }

  public boolean isRekeyed(final UUID repoId) {
    return this.previousKeyIds.containsKey(repoId);
  }

  @Override
  protected Optional<RepoKey> findCurrentKey(final UUID repoId) {
    return this.storageMasterKeyService.withWrapper(
        wrapper ->
            this.repoStorageKeyTxService.findCurrentKey(repoId).map(key -> unwrap(wrapper, key)));
  }

  @Override
  protected Optional<RepoKey> findKey(final UUID keyId) {
    return this.storageMasterKeyService.withWrapper(
        wrapper -> this.repoStorageKeyTxService.findKey(keyId).map(key -> unwrap(wrapper, key)));
  }

  @Override
  protected RepoKey createKey(final UUID repoId) {
    return this.storageMasterKeyService.withWrapper(wrapper -> this.createKey(repoId, wrapper));
  }

  private RepoKey createKey(final UUID repoId, final KeyWrapper wrapper) {
    final var bytes = new byte[RepoKey.KEY_LENGTH];
    RANDOM.nextBytes(bytes);

    try {
      final var stored =
          this.repoStorageKeyTxService.createKey(repoId, wrapper.wrap(bytes), wrapper.keyId());

      return new RepoKey(stored.getId(), bytes);
    } finally {
      Arrays.fill(bytes, (byte) 0);
    }
  }

  private static RepoKey unwrap(final KeyWrapper wrapper, final RepoStorageKey stored) {
    final var bytes = wrapper.unwrap(stored.getWrappedKey());

    try {
      return new RepoKey(stored.getId(), bytes);
    } finally {
      Arrays.fill(bytes, (byte) 0);
    }
  }
}
