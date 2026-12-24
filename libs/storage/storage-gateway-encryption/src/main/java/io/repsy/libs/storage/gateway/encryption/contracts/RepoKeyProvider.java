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
package io.repsy.libs.storage.gateway.encryption.contracts;

import io.repsy.libs.storage.gateway.encryption.dtos.RepoKey;
import java.util.Optional;
import java.util.UUID;

/**
 * The data keys of the repositories (RPS-2950). Each repository has its own 256-bit data key, kept
 * wrapped by the master key; the content of every object of the repository is encrypted with a key
 * derived from it. The product implements this contract (Repsy OS keeps the wrapped keys in its
 * database); the storage only asks for the plain key.
 */
public interface RepoKeyProvider {

  /**
   * The key new objects of the repository are encrypted with, created on first use. A key created
   * here must be stored for good before it is returned, even when the caller's transaction rolls
   * back afterwards: an object encrypted with it may already be in the storage.
   */
  RepoKey getCurrentKey(UUID repoId);

  /**
   * The key with the id an object header names.
   *
   * @throws java.util.NoSuchElementException when no key has this id (it was deleted, so the
   *     objects it encrypted are gone for good)
   */
  RepoKey getKey(UUID keyId);

  /**
   * The key the path key of the repository is derived from (RPS-2967): the names of its objects are
   * encrypted with it. Defaults to the current key: a repository has one key, and while a rekey
   * (RPS-2952) gives it a second one, new names are made with the new key and the old ones are
   * found through {@link #findPreviousPathKey}.
   */
  default RepoKey getPathKey(final UUID repoId) {
    return this.getCurrentKey(repoId);
  }

  /**
   * The key the names of the repository's objects were made with before its rekey (RPS-2952), while
   * the rekey moves them to the names of {@link #getPathKey}; empty when no rekey runs. Until then
   * an object is looked for under both names.
   */
  default Optional<RepoKey> findPreviousPathKey(final UUID repoId) {
    return Optional.empty();
  }

  /**
   * Whether the repository has a key, without creating one (RPS-2979): the purge of the trash looks
   * only into the repositories that have stored something encrypted. Defaults to true for a
   * provider that cannot tell.
   */
  default boolean hasKey(final UUID repoId) {
    return true;
  }
}
