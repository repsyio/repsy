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
package io.repsy.libs.storage.gateway.encryption.strategies;

import io.repsy.libs.storage.gateway.encryption.contracts.RepoKeyProvider;
import io.repsy.libs.storage.gateway.encryption.dtos.RepoKey;
import java.security.SecureRandom;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/** Keys held in memory: one per repository, created on first use. */
public final class InMemoryRepoKeyProvider implements RepoKeyProvider {

  private static final SecureRandom RANDOM = new SecureRandom();

  private final Map<UUID, RepoKey> currentByRepo = new ConcurrentHashMap<>();
  private final Map<UUID, RepoKey> byKeyId = new ConcurrentHashMap<>();
  private final Map<UUID, RepoKey> pathKeyByRepo = new ConcurrentHashMap<>();
  private final Map<UUID, RepoKey> previousPathKeyByRepo = new ConcurrentHashMap<>();
  private final Set<UUID> brokenRepos = ConcurrentHashMap.newKeySet();

  @Override
  public RepoKey getCurrentKey(final UUID repoId) {
    return this.currentByRepo.computeIfAbsent(repoId, _ -> this.newKey());
  }

  @Override
  public boolean hasKey(final UUID repoId) {
    if (this.brokenRepos.contains(repoId)) {
      throw new IllegalStateException("The key of " + repoId + " cannot be unwrapped");
    }

    return this.currentByRepo.containsKey(repoId);
  }

  /** Makes the key of the repository unreadable, as a key wrapped by a lost master key is. */
  public void breakKey(final UUID repoId) {
    this.brokenRepos.add(repoId);
  }

  /** The first key of the repository: a rotation keeps the stored names. */
  @Override
  public RepoKey getPathKey(final UUID repoId) {
    return this.pathKeyByRepo.computeIfAbsent(repoId, this::getCurrentKey);
  }

  @Override
  public RepoKey getKey(final UUID keyId) {
    final var key = this.byKeyId.get(keyId);

    if (key == null) {
      throw new NoSuchElementException("No key " + keyId);
    }

    return key;
  }

  /** Gives the repository a new current key; objects written before keep the old one. */
  public RepoKey rotate(final UUID repoId) {
    final var key = this.newKey();
    this.currentByRepo.put(repoId, key);
    return key;
  }

  @Override
  public Optional<RepoKey> findPreviousPathKey(final UUID repoId) {
    return Optional.ofNullable(this.previousPathKeyByRepo.get(repoId));
  }

  /**
   * Starts a rekey (RPS-2952): a new current key that makes the new names, the old path key kept as
   * the previous one.
   */
  public RepoKey beginRekey(final UUID repoId) {
    final var previous = this.getPathKey(repoId);
    final var key = this.rotate(repoId);
    this.pathKeyByRepo.put(repoId, key);
    this.previousPathKeyByRepo.put(repoId, previous);
    return key;
  }

  /** Ends a rekey: the previous path key is no longer looked at. */
  public void endRekey(final UUID repoId) {
    this.previousPathKeyByRepo.remove(repoId);
  }

  /** Forgets every key of the repository, as a purge does (crypto-shredding). */
  public void forget(final UUID keyId) {
    this.byKeyId.remove(keyId);
  }

  private RepoKey newKey() {
    final var bytes = new byte[RepoKey.KEY_LENGTH];
    RANDOM.nextBytes(bytes);
    final var key = new RepoKey(UUID.randomUUID(), bytes);
    this.byKeyId.put(key.keyId(), key);
    return key;
  }
}
