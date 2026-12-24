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
package io.repsy.libs.storage.gateway.encryption.keys;

import io.repsy.libs.storage.gateway.encryption.contracts.RepoKeyProvider;
import io.repsy.libs.storage.gateway.encryption.dtos.RepoKey;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The cache of {@link RepoKeyProvider}: a key is unwrapped once and then held in memory, so a read
 * or write does not go to the key store. A product stores the wrapped keys and implements the three
 * lookups; a repository's first write creates its key, at most once per repository in this JVM.
 */
public abstract class AbstractRepoKeyProvider implements RepoKeyProvider {

  private final Map<UUID, RepoKey> keysById = new ConcurrentHashMap<>();
  private final Map<UUID, RepoKey> currentKeysByRepo = new ConcurrentHashMap<>();

  @Override
  public final RepoKey getCurrentKey(final UUID repoId) {
    return this.currentKeysByRepo.computeIfAbsent(
        repoId,
        id -> {
          final var key = this.findCurrentKey(id).orElseGet(() -> this.createKey(id));
          this.keysById.put(key.keyId(), key);
          return key;
        });
  }

  @Override
  public final RepoKey getKey(final UUID keyId) {
    final var cached = this.keysById.get(keyId);

    if (cached != null) {
      return cached;
    }

    final var key =
        this.findKey(keyId).orElseThrow(() -> new NoSuchElementException("No key " + keyId));
    this.keysById.put(keyId, key);

    return key;
  }

  @Override
  public boolean hasKey(final UUID repoId) {
    return this.currentKeysByRepo.containsKey(repoId) || this.findCurrentKey(repoId).isPresent();
  }

  /**
   * Forgets the current key of the repository, so the next lookup reads it again: a rekey
   * (RPS-2952) gave the repository a new one.
   */
  public void evictCurrentKey(final UUID repoId) {
    this.currentKeysByRepo.remove(repoId);
  }

  /** Forgets the key with this id: a rekey or a purge deleted it (RPS-2952). */
  public void evictKey(final UUID keyId) {
    this.keysById.remove(keyId);
    this.currentKeysByRepo.values().removeIf(key -> key.keyId().equals(keyId));
  }

  /** The newest stored key of the repository, unwrapped. */
  protected abstract Optional<RepoKey> findCurrentKey(UUID repoId);

  /** The stored key with this id, unwrapped. */
  protected abstract Optional<RepoKey> findKey(UUID keyId);

  /**
   * Creates a random key for the repository and stores it wrapped, for good: in a transaction of
   * its own that is committed before this returns.
   */
  protected abstract RepoKey createKey(UUID repoId);
}
