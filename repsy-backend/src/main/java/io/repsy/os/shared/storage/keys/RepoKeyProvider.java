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
import io.repsy.os.shared.crypto.SecretCipherService;
import io.repsy.os.shared.storage.entities.RepoStorageKey;
import io.repsy.os.shared.storage.services.RepoStorageKeyTxService;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * The repository data keys of the storage encryption (RPS-2950), kept in the {@code
 * repo_storage_key} table wrapped by the master key, the {@code storage} key of {@link
 * SecretCipherService} ({@code STORAGE_ENCRYPT_KEY}). Created only while the storage encryption is
 * on ({@code StorageEncryptionConfig}), which refuses to start without the master key.
 */
public class RepoKeyProvider extends AbstractRepoKeyProvider {

  private static final SecureRandom RANDOM = new SecureRandom();

  private final RepoStorageKeyTxService repoStorageKeyTxService;
  private final SecretCipherService secretCipherService;

  public RepoKeyProvider(
      final RepoStorageKeyTxService repoStorageKeyTxService,
      final SecretCipherService secretCipherService) {
    if (!secretCipherService.hasKey(SecretCipherService.STORAGE_KEY_ID)) {
      throw new IllegalStateException(
          "The storage encryption is on (STORAGE_ENCRYPTION_ENABLED) but its master key"
              + " STORAGE_ENCRYPT_KEY (repsy.crypto.keys.storage) is not set");
    }

    this.repoStorageKeyTxService = repoStorageKeyTxService;
    this.secretCipherService = secretCipherService;
  }

  @Override
  protected Optional<RepoKey> findCurrentKey(final UUID repoId) {
    return this.repoStorageKeyTxService.findCurrentKey(repoId).map(this::unwrap);
  }

  @Override
  protected Optional<RepoKey> findKey(final UUID keyId) {
    return this.repoStorageKeyTxService.findKey(keyId).map(this::unwrap);
  }

  @Override
  protected RepoKey createKey(final UUID repoId) {
    final var bytes = new byte[RepoKey.KEY_LENGTH];
    RANDOM.nextBytes(bytes);

    final var wrapped =
        this.secretCipherService.encrypt(
            SecretCipherService.STORAGE_KEY_ID, Base64.getEncoder().encodeToString(bytes));
    final var stored = this.repoStorageKeyTxService.createKey(repoId, wrapped);

    return new RepoKey(stored.getId(), bytes);
  }

  private RepoKey unwrap(final RepoStorageKey stored) {
    final var base64 =
        Objects.requireNonNull(
            this.secretCipherService.decrypt(stored.getWrappedKey()),
            "The wrapped key of " + stored.getId() + " is empty");

    return new RepoKey(stored.getId(), Base64.getDecoder().decode(base64));
  }
}
