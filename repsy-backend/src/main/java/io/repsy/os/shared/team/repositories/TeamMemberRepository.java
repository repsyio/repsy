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

import io.repsy.os.shared.team.dtos.TeamMemberListItem;
import io.repsy.os.shared.team.entities.TeamMember;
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
public interface TeamMemberRepository extends JpaRepository<TeamMember, UUID> {

  Optional<TeamMember> findByTeamIdAndUserId(UUID teamId, UUID userId);

  long countByTeamId(UUID teamId);

  /** The team memberships of a user, of every team. */
  List<TeamMember> findByUserId(UUID userId);

  /** The members of a team, with their usernames. */
  @Query(
      value =
          "select new io.repsy.os.shared.team.dtos.TeamMemberListItem(u.username, m.createdAt) "
              + "from TeamMember m join User u on u.id = m.userId where m.teamId = :teamId",
      countQuery = "select count(m) from TeamMember m where m.teamId = :teamId")
  Page<TeamMemberListItem> findByTeamId(@Param("teamId") UUID teamId, Pageable pageable);
}
