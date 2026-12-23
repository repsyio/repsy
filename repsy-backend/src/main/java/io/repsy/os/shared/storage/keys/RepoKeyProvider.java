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
import java.util.Optional;
import java.util.UUID;

/**
 * The repository data keys of the storage encryption (RPS-2950), kept in the {@code
 * repo_storage_key} table wrapped by the master key (RPS-2951) through the {@link KeyWrapper} of
 * {@link StorageMasterKeyService}. The path key of RPS-2967 is derived from the repository key by
 * the storage library. While the master key is not set up, every lookup throws {@link
 * io.repsy.os.shared.storage.exceptions.StorageEncryptionNotReadyException}, so nothing is read or
 * written.
 */
public class RepoKeyProvider extends AbstractRepoKeyProvider {

  private static final SecureRandom RANDOM = new SecureRandom();

  private final RepoStorageKeyTxService repoStorageKeyTxService;
  private final StorageMasterKeyService storageMasterKeyService;

  public RepoKeyProvider(
      final RepoStorageKeyTxService repoStorageKeyTxService,
      final StorageMasterKeyService storageMasterKeyService) {
    this.repoStorageKeyTxService = repoStorageKeyTxService;
    this.storageMasterKeyService = storageMasterKeyService;
  }

  @Override
  protected Optional<RepoKey> findCurrentKey(final UUID repoId) {
    final var wrapper = this.storageMasterKeyService.requireWrapper();

    return this.repoStorageKeyTxService.findCurrentKey(repoId).map(key -> unwrap(wrapper, key));
  }

  @Override
  protected Optional<RepoKey> findKey(final UUID keyId) {
    final var wrapper = this.storageMasterKeyService.requireWrapper();

    return this.repoStorageKeyTxService.findKey(keyId).map(key -> unwrap(wrapper, key));
  }

  @Override
  protected RepoKey createKey(final UUID repoId) {
    final var wrapper = this.storageMasterKeyService.requireWrapper();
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
