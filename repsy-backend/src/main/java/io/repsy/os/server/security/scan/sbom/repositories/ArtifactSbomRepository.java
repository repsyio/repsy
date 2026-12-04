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
package io.repsy.os.server.security.scan.sbom.repositories;

import io.repsy.os.server.security.scan.sbom.dtos.SbomSource;
import io.repsy.os.server.security.scan.sbom.entities.ArtifactSbom;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

public interface ArtifactSbomRepository extends JpaRepository<ArtifactSbom, UUID> {

  Optional<ArtifactSbom> findByRepoIdAndArtifactNameAndArtifactVersionAndFormatAndSource(
      UUID repoId, String artifactName, String artifactVersion, String format, SbomSource source);

  List<ArtifactSbom> findAllByRepoIdAndArtifactNameAndArtifactVersion(
      UUID repoId, String artifactName, String artifactVersion);

  List<ArtifactSbom> findAllByRepoIdAndArtifactNameAndArtifactVersionOrderByFormatAscSourceAsc(
      UUID repoId, String artifactName, String artifactVersion);

  /** Re-keys the SBOMs of a version, as the scans of the version are re-keyed. */
  @Modifying
  @Query(
      """
      update ArtifactSbom s
      set s.artifactVersion = :newVersion
      where s.repoId = :repoId
        and lower(s.artifactName) = :artifactName
        and s.artifactVersion = :oldVersion""")
  int updateArtifactVersion(UUID repoId, String artifactName, String oldVersion, String newVersion);
}
