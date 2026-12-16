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
package io.repsy.os.shared.team.services;

import io.repsy.core.web.utils.LikePatterns;
import io.repsy.os.generated.model.RepoPermissionSource;
import io.repsy.os.generated.model.RepoUserListItem;
import io.repsy.os.generated.model.UserRole;
import io.repsy.os.shared.team.dtos.TeamGrant;
import io.repsy.os.shared.team.repositories.TeamRepoRepository;
import io.repsy.os.shared.user.entities.User;
import io.repsy.os.shared.user.repositories.UserRepository;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * What the teams of a user give on a repository (RPS-2877). In OS every user reads and writes every
 * repository and an ADMIN manages it (the user's own, {@code DIRECT}, permission); a team grant
 * raises that, so the effective permission is the highest of the two. Only a {@code MANAGE} grant
 * can raise a USER's, so it is the one the authorization asks for.
 */
@Service
@RequiredArgsConstructor
public class TeamGrantService {

  private static final Comparator<TeamGrant> GRANT_ORDER =
      Comparator.comparing(TeamGrant::canManage)
          .thenComparing(TeamGrant::canWrite)
          .reversed()
          .thenComparing(TeamGrant::teamSlug);

  private final TeamRepoRepository teamRepoRepository;
  private final UserRepository userRepository;

  /** Whether a team of {@code userId} manages {@code repoId}. */
  @Transactional(readOnly = true)
  public boolean managesViaTeam(final UUID userId, final UUID repoId) {

    return this.grants(repoId, List.of(userId)).stream().anyMatch(TeamGrant::canManage);
  }

  /**
   * Every user with their effective permission on the repository and its source, a page. Of sources
   * with the same level the user's own comes first, as Repsy Cloud orders them.
   */
  @Transactional(readOnly = true)
  public Page<RepoUserListItem> listRepoUsers(
      final UUID repoId, final String search, final Pageable pageable) {

    final var users =
        this.userRepository.findAllWithSearch(
            search.isBlank() ? null : LikePatterns.of("%", search.strip(), "%"), pageable);
    final var highest = new HashMap<UUID, TeamGrant>();

    if (!users.isEmpty()) {
      final var ids = users.map(User::getId).getContent();

      // The grants come highest first, so the first one of a user is theirs.
      for (final var grant : this.grants(repoId, ids)) {
        highest.putIfAbsent(grant.userId(), grant);
      }
    }

    return users.map(user -> toItem(user, highest.get(user.getId())));
  }

  /**
   * The grants the teams of {@code userIds} give on a repository, a team's permission on every
   * repository included (RPS-2916), the highest first and, of the same level, by team slug.
   */
  private List<TeamGrant> grants(final UUID repoId, final List<UUID> userIds) {

    final var grants = new ArrayList<>(this.teamRepoRepository.findGrants(repoId, userIds));
    grants.addAll(this.teamRepoRepository.findAllReposGrants(userIds));
    grants.sort(GRANT_ORDER);

    return grants;
  }

  private static RepoUserListItem toItem(final User user, final @Nullable TeamGrant grant) {

    final var admin = user.getRole() == io.repsy.os.shared.user.entities.UserRole.ADMIN;
    final var item =
        RepoUserListItem.builder()
            .username(user.getUsername())
            .role(UserRole.valueOf(user.getRole().name()))
            .canRead(true)
            .canWrite(true)
            .canManage(admin)
            .createdAt(user.getCreatedAt())
            .permissionSource(RepoPermissionSource.DIRECT);

    // A team raises a USER's permission only by managing; an ADMIN manages already.
    if (grant != null && grant.canManage() && !admin) {
      item.canManage(true).permissionSource(RepoPermissionSource.TEAM).team(grant.teamSlug());
    }

    return item.build();
  }
}
