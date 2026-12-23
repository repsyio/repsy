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

import io.repsy.os.shared.storage.entities.RepoStorageKey;
import io.repsy.os.shared.storage.repositories.RepoStorageKeyRepository;
import java.util.Optional;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** The persistence of the repository data keys (RPS-2950). */
@Service
@RequiredArgsConstructor
public class RepoStorageKeyTxService {

  private final RepoStorageKeyRepository repoStorageKeyRepository;

  /**
   * Stores a new wrapped key in a transaction of its own: an object encrypted with it may be stored
   * before the caller's transaction ends, so the key has to survive a rollback of that transaction.
   */
  @Transactional(propagation = Propagation.REQUIRES_NEW)
  public RepoStorageKey createKey(
      final UUID repoId, final String wrappedKey, final String masterKeyId) {
    final var key = new RepoStorageKey();
    key.setRepoId(repoId);
    key.setWrappedKey(wrappedKey);
    key.setMasterKeyId(masterKeyId);

    return this.repoStorageKeyRepository.saveAndFlush(key);
  }

  @Transactional(readOnly = true)
  public Optional<RepoStorageKey> findCurrentKey(final UUID repoId) {
    return this.repoStorageKeyRepository.findFirstByRepoIdOrderByCreatedAtDescIdDesc(repoId);
  }

  @Transactional(readOnly = true)
  public Optional<RepoStorageKey> findKey(final UUID keyId) {
    return this.repoStorageKeyRepository.findById(keyId);
  }
}
