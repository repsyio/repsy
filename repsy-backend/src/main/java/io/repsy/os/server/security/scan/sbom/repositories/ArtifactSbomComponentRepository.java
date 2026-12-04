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

import io.repsy.os.server.security.scan.sbom.dtos.SbomComponentMatch;
import io.repsy.os.server.security.scan.sbom.entities.ArtifactSbomComponent;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

/** The components of the stored SBOMs (RPS-2818). */
public interface ArtifactSbomComponentRepository
    extends JpaRepository<ArtifactSbomComponent, UUID> {

  String MATCH =
      """
      select new io.repsy.os.server.security.scan.sbom.dtos.SbomComponentMatch(
        r.name, r.type, s.artifactName, s.artifactVersion, s.format, s.source,
        c.name, c.version, c.purl, c.type)
      from ArtifactSbomComponent c
      join ArtifactSbom s on s.id = c.sbomId
      join Repo r on r.id = s.repoId
      """;

  String COUNT =
      """
      select count(c)
      from ArtifactSbomComponent c
      """;

  String BY_PREFIX =
      """
      where (c.nameKey like :prefix escape '\\' or c.purlKey like :prefix escape '\\')
      """;

  String AND_VERSION = " and c.version = :version";

  /**
   * The components whose lower case name or purl starts with {@code prefix}, a LIKE pattern that
   * ends in {@code %} and escapes its own wildcards with a backslash.
   */
  @Query(value = MATCH + BY_PREFIX, countQuery = COUNT + BY_PREFIX)
  Page<SbomComponentMatch> findByPrefix(String prefix, Pageable pageable);

  /** {@link #findByPrefix}, of one component version exactly. */
  @Query(value = MATCH + BY_PREFIX + AND_VERSION, countQuery = COUNT + BY_PREFIX + AND_VERSION)
  Page<SbomComponentMatch> findByPrefixAndVersion(String prefix, String version, Pageable pageable);

  /** Every component, when the search has no text. */
  @Query(value = MATCH, countQuery = COUNT)
  Page<SbomComponentMatch> findAllMatches(Pageable pageable);

  /** The components of one version exactly, when the search has no text. */
  @Query(
      value = MATCH + "where c.version = :version",
      countQuery = COUNT + "where c.version = :version")
  Page<SbomComponentMatch> findByVersion(String version, Pageable pageable);

  /** Takes away the components of an SBOM, before it is indexed again. */
  @Modifying
  @Query("delete from ArtifactSbomComponent c where c.sbomId = :sbomId")
  int deleteBySbomId(UUID sbomId);
}
