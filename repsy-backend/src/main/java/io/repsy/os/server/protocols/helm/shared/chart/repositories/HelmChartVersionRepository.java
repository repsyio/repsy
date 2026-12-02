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
package io.repsy.os.server.protocols.helm.shared.chart.repositories;

import io.repsy.os.server.protocols.helm.shared.chart.dtos.HelmRetentionVersionItem;
import io.repsy.os.server.protocols.helm.shared.chart.entities.HelmChart;
import io.repsy.os.server.protocols.helm.shared.chart.entities.HelmChartVersion;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

@Repository
public interface HelmChartVersionRepository extends JpaRepository<HelmChartVersion, UUID> {

  Optional<HelmChartVersion> findByChartAndVersion(HelmChart chart, String version);

  List<HelmChartVersion> findAllByChart(HelmChart chart);

  /** Newest first; the time-ordered UUIDv7 id breaks ties between versions created together. */
  List<HelmChartVersion> findAllByChartOrderByCreatedAtDescIdDesc(HelmChart chart);

  /**
   * The newest version of the chart, picked like {@link #findAllByChartOrderByCreatedAtDescIdDesc}.
   */
  Optional<HelmChartVersion> findFirstByChartOrderByCreatedAtDescIdDesc(HelmChart chart);

  /** One page of the chart's versions whose version contains {@code version}, any case. */
  Page<HelmChartVersion> findAllByChartAndVersionContainingIgnoreCase(
      HelmChart chart, String version, Pageable pageable);

  List<HelmChartVersion> findAllByChartRepoId(UUID repoId);

  boolean existsByChartRepoIdAndDigest(UUID repoId, String digest);

  void deleteAllByChart(HelmChart chart);

  @Query(
      """
      SELECT v FROM HelmChartVersion v
      WHERE v.chart.repo.id = :repoId
        AND v.chart.name = :name
        AND v.version = :version
      """)
  Optional<HelmChartVersion> findByRepoIdAndNameAndVersion(
      @Param("repoId") UUID repoId, @Param("name") String name, @Param("version") String version);

  /**
   * The latest version of each chart whose name matches {@code pattern} (built by {@code
   * LikePatterns}: lower-cased, {@code %} and {@code _} escaped): exactly one row per chart.
   * Versions created in the same instant are told apart by their id (the same order {@link
   * #findAllByChartOrderByCreatedAtDescIdDesc} lists them in), so a chart is never listed twice.
   */
  @Query(
      value =
          """
          SELECT v FROM HelmChartVersion v
          WHERE v.chart.repo.id = :repoId
            AND LOWER(v.chart.name) LIKE :pattern ESCAPE '\\'
            AND NOT EXISTS (
              SELECT 1 FROM HelmChartVersion v2
              WHERE v2.chart.id = v.chart.id
                AND (v2.createdAt > v.createdAt
                  OR (v2.createdAt = v.createdAt AND v2.id > v.id))
            )
          """,
      countQuery =
          """
          SELECT COUNT(DISTINCT v.chart.id) FROM HelmChartVersion v
          WHERE v.chart.repo.id = :repoId
            AND LOWER(v.chart.name) LIKE :pattern ESCAPE '\\'
          """)
  Page<HelmChartVersion> findLatestByRepoIdAndQuery(
      @Param("repoId") UUID repoId, @Param("pattern") String pattern, Pageable pageable);

  /**
   * Every version of every chart of the repo, pushed the classic way or as OCI, for its retention
   * policy (RPS-2800).
   */
  @Query(
      """
      select c.name as packageName, v.version as version, v.createdAt as createdAt,
        v.size as size
      from HelmChartVersion v
        join v.chart c
      where c.repo.id = :repoId
      """)
  List<HelmRetentionVersionItem> findRetentionVersionsByRepoId(@Param("repoId") UUID repoId);
}
