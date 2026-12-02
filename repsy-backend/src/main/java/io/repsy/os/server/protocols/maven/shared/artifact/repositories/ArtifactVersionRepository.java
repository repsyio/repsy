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
package io.repsy.os.server.protocols.maven.shared.artifact.repositories;

import io.repsy.os.server.protocols.maven.shared.artifact.dtos.ArtifactVersionListItem;
import io.repsy.os.server.protocols.maven.shared.artifact.dtos.ArtifactVersionRetentionItem;
import io.repsy.os.server.protocols.maven.shared.artifact.entities.ArtifactVersion;
import io.repsy.protocols.maven.shared.artifact.dtos.RegisteredVersion;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.stereotype.Repository;

@Repository
public interface ArtifactVersionRepository extends JpaRepository<ArtifactVersion, UUID> {

  @Query(
      """
        select count(av)
        from ArtifactVersion av
        join av.artifact a
        join a.repo r
        where
        r.id = :repoId
        and
        a.groupName = :groupName
        and
        a.artifactName = :artifactName""")
  long countByRepoIdAndGroupNameAndArtifactName(UUID repoId, String groupName, String artifactName);

  /** The versions of every artifact of a group, which is what deleting the group removes. */
  @Query(
      """
        select count(av)
        from ArtifactVersion av
        join av.artifact a
        where a.repo.id = :repoId
        and a.groupName = :groupName""")
  long countByRepoIdAndGroupName(UUID repoId, String groupName);

  /**
   * The versions of the artifact whose name contains {@code versionName}. Pass {@link
   * Pageable#unpaged()} for every one of them: Maven version order (RPS-1665) is not a database
   * {@code ORDER BY}, {@code versionName} sorts as a string there, so {@code 1.9.0} would sit above
   * {@code 1.10.0}. The service sorts the whole set with {@code ComparableVersion} and slices the
   * requested page from it instead.
   */
  @Query(
      """
        select av from ArtifactVersion av
        join av.artifact a
        where a.repo.id = :repoId
        and a.groupName = :groupName
        and a.artifactName = :artifactName
        and av.versionName like %:versionName%
      """)
  Page<ArtifactVersionListItem> findAllByRepoIdAndGroupNameAndArtifactNameContainsVersionName(
      UUID repoId, String groupName, String artifactName, String versionName, Pageable pageable);

  /**
   * The versions of the artifact; {@link Pageable#unpaged()} returns them all (see the note on
   * {@link #findAllByRepoIdAndGroupNameAndArtifactNameContainsVersionName}).
   */
  @Query(
      """
        select av from ArtifactVersion av
        join av.artifact a
        join a.repo r
        where r.id = :repoId
        and a.groupName = :groupName
        and a.artifactName = :artifactName
      """)
  Page<ArtifactVersionListItem> findAllByRepoIdAndGroupNameAndArtifactName(
      UUID repoId, String groupName, String artifactName, Pageable pageable);

  /**
   * Every version of an artifact with the time it was last registered, which is all the generated
   * artifact-level {@code maven-metadata.xml} needs (RPS-1369). A row that has no {@code
   * lastUpdatedAt} falls back to its {@code createdAt}. It reads the two indexes of the artifact
   * and its versions and returns no row for an artifact that is not registered.
   */
  @Query(
      """
        select new io.repsy.protocols.maven.shared.artifact.dtos.RegisteredVersion(
          av.versionName, coalesce(av.lastUpdatedAt, av.createdAt))
        from ArtifactVersion av
        join av.artifact a
        where a.repo.id = :repoId
        and a.groupName = :groupName
        and a.artifactName = :artifactName
      """)
  List<RegisteredVersion> findRegisteredVersions(
      UUID repoId, String groupName, String artifactName);

  /**
   * Every version of every artifact of a repo, with the artifact's release, in one query: what a
   * retention policy chooses from (RPS-2801).
   */
  @Query(
      """
        select new io.repsy.os.server.protocols.maven.shared.artifact.dtos.ArtifactVersionRetentionItem(
          a.groupName, a.artifactName, av.versionName, av.type,
          coalesce(av.createdAt, av.lastUpdatedAt), a.release)
        from ArtifactVersion av
        join av.artifact a
        where a.repo.id = :repoId
      """)
  List<ArtifactVersionRetentionItem> findRetentionItemsByRepoId(UUID repoId);

  List<ArtifactVersion> findByArtifactId(UUID artifactId);

  Optional<ArtifactVersion> findByArtifactIdAndVersionName(UUID artifactId, String versionName);

  /**
   * The ids of the versions of a repo after {@code after}, in id order and at most a page of them:
   * a repo of any size is walked page by page, and a version added meanwhile is either met or was
   * recomputed by its own upload (RPS-1316).
   */
  @Query(
      """
        select v.id from ArtifactVersion v
        where v.artifact.repo.id = :repoId and v.id > :after
        order by v.id
      """)
  List<UUID> findIdsByRepoIdAfter(UUID repoId, UUID after, Pageable pageable);

  /**
   * Takes the row lock of a version without changing it: the statement is an update, so the lock is
   * the one an update takes (it does not block the insert of a signature row that references the
   * version) and it is held until the transaction ends (RPS-1188).
   */
  @Modifying(flushAutomatically = true)
  @Query("update ArtifactVersion v set v.signed = v.signed where v.id = :versionId")
  void lockForSignedUpdate(UUID versionId);

  @Modifying(flushAutomatically = true)
  @Query("update ArtifactVersion v set v.signed = :signed where v.id = :versionId")
  void updateSigned(UUID versionId, boolean signed);

  /**
   * The {@code pgpVerifyAllSignaturesEnabled} setting of the repo a version belongs to, as it is
   * committed now. It is a scalar query, so it goes to the database even when the repo row is
   * already in the persistence context of the transaction, with a value read before a toggle
   * committed (RPS-1323).
   */
  @Query(
      """
        select r.pgpVerifyAllSignaturesEnabled
        from ArtifactVersion v join v.artifact a join a.repo r
        where v.id = :versionId
      """)
  Optional<Boolean> findVerifyAllSignaturesEnabledByVersionId(UUID versionId);
}
