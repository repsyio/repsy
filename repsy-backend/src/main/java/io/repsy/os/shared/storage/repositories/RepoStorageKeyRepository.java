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
package io.repsy.os.shared.storage.repositories;

import io.repsy.os.shared.storage.entities.RepoStorageKey;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

@Repository
public interface RepoStorageKeyRepository extends JpaRepository<RepoStorageKey, UUID> {

  /** The newest key of the repository: the one new objects are encrypted with. */
  Optional<RepoStorageKey> findFirstByRepoIdOrderByCreatedAtDescIdDesc(UUID repoId);

  /** The newest key of any repository, the one the startup check unwraps. */
  Optional<RepoStorageKey> findFirstByOrderByCreatedAtDescIdDesc();

  /**
   * The number of repositories per master key id, for the diagnostics. A key of RPS-2950 not yet
   * marked has a null master key id.
   */
  @Query(
      "select k.masterKeyId as masterKeyId, count(distinct k.repoId) as repoCount"
          + " from RepoStorageKey k group by k.masterKeyId order by k.masterKeyId")
  List<MasterKeyUsage> countReposByMasterKeyId();

  /**
   * Marks the keys of RPS-2950, which hold no master key id, as wrapped by {@code masterKeyId}.
   * Only one master key existed before RPS-2951, and the table holds one row per repository and
   * rotation, so it is small.
   */
  @Modifying
  @Query("update RepoStorageKey k set k.masterKeyId = :masterKeyId where k.masterKeyId is null")
  int updateUnmarkedMasterKeyId(@Param("masterKeyId") String masterKeyId);

  /** A row of {@link #countReposByMasterKeyId}. */
  interface MasterKeyUsage {
    @Nullable String getMasterKeyId();

    long getRepoCount();
  }
}
