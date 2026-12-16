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
package io.repsy.os.shared.team.repositories;

import io.repsy.os.shared.team.dtos.TeamGrant;
import io.repsy.os.shared.team.dtos.TeamRepoListItem;
import io.repsy.os.shared.team.entities.TeamRepo;
import java.util.Collection;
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
public interface TeamRepoRepository extends JpaRepository<TeamRepo, UUID> {

  Optional<TeamRepo> findByTeamIdAndRepoId(UUID teamId, UUID repoId);

  long countByTeamId(UUID teamId);

  /** The repositories a team is granted, with their names. */
  @Query(
      value =
          "select new io.repsy.os.shared.team.dtos.TeamRepoListItem("
              + "r.name, g.canWrite, g.canManage, g.createdAt) "
              + "from TeamRepo g join Repo r on r.id = g.repoId where g.teamId = :teamId",
      countQuery = "select count(g) from TeamRepo g where g.teamId = :teamId")
  Page<TeamRepoListItem> findByTeamId(@Param("teamId") UUID teamId, Pageable pageable);

  /**
   * The grants the teams of {@code userIds} give on one repository, the highest first and, of the
   * same level, by team slug.
   */
  @Query(
      """
      select new io.repsy.os.shared.team.dtos.TeamGrant(m.userId, t.slug, g.canWrite, g.canManage)
      from TeamRepo g, TeamMember m, Team t
      where g.repoId = :repoId and m.teamId = g.teamId and t.id = g.teamId
        and m.userId in :userIds
      order by g.canManage desc, g.canWrite desc, t.slug asc
      """)
  List<TeamGrant> findGrants(
      @Param("repoId") UUID repoId, @Param("userIds") Collection<UUID> userIds);

  /**
   * The permissions on every repository (RPS-2916) the teams of {@code userIds} hold, as grants,
   * the highest first and, of the same level, by team slug.
   */
  @Query(
      """
      select new io.repsy.os.shared.team.dtos.TeamGrant(m.userId, t.slug, t.allReposPermission)
      from Team t, TeamMember m
      where m.teamId = t.id and t.allReposPermission is not null and m.userId in :userIds
      order by t.slug asc
      """)
  List<TeamGrant> findAllReposGrants(@Param("userIds") Collection<UUID> userIds);
}
