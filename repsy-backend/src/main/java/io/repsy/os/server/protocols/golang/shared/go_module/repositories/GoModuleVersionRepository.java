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
package io.repsy.os.server.protocols.golang.shared.go_module.repositories;

import io.repsy.os.server.protocols.golang.shared.go_module.dtos.GoModuleVersionListItem;
import io.repsy.os.server.protocols.golang.shared.go_module.dtos.GoRetentionVersionItem;
import io.repsy.os.server.protocols.golang.shared.go_module.entities.GoModuleVersion;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.stereotype.Repository;

@Repository
public interface GoModuleVersionRepository extends JpaRepository<GoModuleVersion, UUID> {

  Optional<GoModuleVersion> findByGoModuleIdAndVersion(UUID moduleId, String version);

  long countByGoModuleId(UUID moduleId);

  @Query("select v.version from GoModuleVersion v where v.goModule.id = :moduleId")
  List<String> findVersionsByModuleId(UUID moduleId);

  @Query(
      """
      select v.id as id, v.version as version, v.goVersion as goVersion, v.createdAt as createdAt
      from GoModuleVersion v
      where v.goModule.id = :moduleId
      order by v.createdAt desc, v.id desc
      """)
  List<GoModuleVersionListItem> findAllByModuleId(UUID moduleId);

  @Query(
      """
      select v.id as id, v.version as version, v.goVersion as goVersion, v.createdAt as createdAt
      from GoModuleVersion v
      where v.goModule.id = :moduleId
        and lower(v.version) like lower(concat('%', :search, '%'))
      """)
  Page<GoModuleVersionListItem> findAllByModuleIdContainsVersion(
      UUID moduleId, String search, Pageable pageable);

  /** Every version of every module of the repo, for its retention policy (RPS-2800). */
  @Query(
      """
      select m.modulePath as packageName, v.version as version, v.createdAt as createdAt
      from GoModuleVersion v
        join v.goModule m
      where m.repo.id = :repoId
      """)
  List<GoRetentionVersionItem> findRetentionVersionsByRepoId(UUID repoId);
}
