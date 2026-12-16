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
package io.repsy.os.shared.team.controllers;

import static org.springframework.http.HttpHeaders.AUTHORIZATION;

import io.repsy.core.web.http.ResponseEntities;
import io.repsy.core.web.paging.SortValidator;
import io.repsy.libs.multiport.annotations.RestApiPort;
import io.repsy.os.generated.model.TeamForm;
import io.repsy.os.generated.model.TeamInfo;
import io.repsy.os.generated.model.TeamItem;
import io.repsy.os.generated.model.TeamMemberItem;
import io.repsy.os.generated.model.TeamRepoForm;
import io.repsy.os.generated.model.TeamRepoItem;
import io.repsy.os.generated.model.TeamUpdateForm;
import io.repsy.os.shared.auth.PanelAuthHelper;
import io.repsy.os.shared.team.services.TeamService;
import io.repsy.os.shared.utils.MultiPortNames;
import jakarta.validation.Valid;
import java.net.URI;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Pageable;
import org.springframework.data.web.PageableDefault;
import org.springframework.data.web.PagedModel;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

/**
 * The teams of the instance (RPS-2877), their members and their grants on repositories: the OS
 * counterpart of Repsy Cloud's {@code OrgTeamController}, without the {@code {orgName}} segment.
 * Every signed-in user reads them (a personal access token with {@code repo:read} too), an ADMIN
 * changes them.
 */
@RestApiPort(MultiPortNames.PORT_API)
@RestController
@RequiredArgsConstructor
public class TeamController {

  private static final String CREATED_AT = "createdAt";
  private static final Set<String> TEAM_SORT_PROPERTIES = Set.of("id", CREATED_AT, "name", "slug");
  private static final Set<String> MEMBER_SORT_PROPERTIES = Set.of("id", CREATED_AT);
  private static final Set<String> REPO_SORT_PROPERTIES = Set.of("id", CREATED_AT);

  private static final String TEAMS = "/api/teams";
  private static final String TEAM = TEAMS + "/{teamSlug}";
  private static final String MEMBERS = TEAM + "/members";
  private static final String MEMBER = MEMBERS + "/{username}";
  private static final String REPOS = TEAM + "/repos";
  private static final String REPO = REPOS + "/{repoName}";
  private static final String ALL_REPOS = TEAM + "/all-repos";

  private final PanelAuthHelper panelAuth;
  private final TeamService teamService;

  @PostMapping(TEAMS)
  public ResponseEntity<TeamInfo> createTeam(
      @RequestHeader(AUTHORIZATION) final String authHeader,
      @Valid @RequestBody final TeamForm form) {

    this.panelAuth.authenticateAdmin(authHeader);

    final var info = this.teamService.create(form);

    return ResponseEntities.created(URI.create(TEAMS + "/" + info.getSlug()), info);
  }

  @GetMapping(TEAMS)
  public PagedModel<TeamItem> listTeams(
      @RequestHeader(AUTHORIZATION) final String authHeader,
      @PageableDefault(sort = "name") final Pageable pageable) {

    this.panelAuth.authenticateRepoReader(authHeader);
    SortValidator.requireSortableBy(pageable, TEAM_SORT_PROPERTIES);

    return new PagedModel<>(this.teamService.list(pageable));
  }

  @GetMapping(TEAM)
  public TeamInfo getTeam(
      @RequestHeader(AUTHORIZATION) final String authHeader, @PathVariable final String teamSlug) {

    this.panelAuth.authenticateRepoReader(authHeader);

    return this.teamService.get(teamSlug);
  }

  @PatchMapping(TEAM)
  public TeamInfo updateTeam(
      @RequestHeader(AUTHORIZATION) final String authHeader,
      @PathVariable final String teamSlug,
      @Valid @RequestBody final TeamUpdateForm form) {

    this.panelAuth.authenticateAdmin(authHeader);

    return this.teamService.update(teamSlug, form);
  }

  @DeleteMapping(TEAM)
  public ResponseEntity<Void> deleteTeam(
      @RequestHeader(AUTHORIZATION) final String authHeader, @PathVariable final String teamSlug) {

    this.panelAuth.authenticateAdmin(authHeader);

    this.teamService.delete(teamSlug);

    return ResponseEntities.noContent();
  }

  @GetMapping(MEMBERS)
  public PagedModel<TeamMemberItem> listTeamMembers(
      @RequestHeader(AUTHORIZATION) final String authHeader,
      @PathVariable final String teamSlug,
      @PageableDefault(sort = CREATED_AT) final Pageable pageable) {

    this.panelAuth.authenticateRepoReader(authHeader);
    SortValidator.requireSortableBy(pageable, MEMBER_SORT_PROPERTIES);

    return new PagedModel<>(this.teamService.listMembers(teamSlug, pageable));
  }

  @PutMapping(MEMBER)
  public TeamMemberItem addTeamMember(
      @RequestHeader(AUTHORIZATION) final String authHeader,
      @PathVariable final String teamSlug,
      @PathVariable final String username) {

    this.panelAuth.authenticateAdmin(authHeader);

    return this.teamService.addMember(teamSlug, username);
  }

  @DeleteMapping(MEMBER)
  public ResponseEntity<Void> removeTeamMember(
      @RequestHeader(AUTHORIZATION) final String authHeader,
      @PathVariable final String teamSlug,
      @PathVariable final String username) {

    this.panelAuth.authenticateAdmin(authHeader);

    this.teamService.removeMember(teamSlug, username);

    return ResponseEntities.noContent();
  }

  @GetMapping(REPOS)
  public PagedModel<TeamRepoItem> listTeamRepos(
      @RequestHeader(AUTHORIZATION) final String authHeader,
      @PathVariable final String teamSlug,
      @PageableDefault(sort = CREATED_AT) final Pageable pageable) {

    this.panelAuth.authenticateRepoReader(authHeader);
    SortValidator.requireSortableBy(pageable, REPO_SORT_PROPERTIES);

    return new PagedModel<>(this.teamService.listRepos(teamSlug, pageable));
  }

  @PutMapping(REPO)
  public TeamRepoItem grantTeamRepo(
      @RequestHeader(AUTHORIZATION) final String authHeader,
      @PathVariable final String teamSlug,
      @PathVariable final String repoName,
      @Valid @RequestBody final TeamRepoForm form) {

    this.panelAuth.authenticateAdmin(authHeader);

    return this.teamService.grantRepo(teamSlug, repoName, form);
  }

  @DeleteMapping(REPO)
  public ResponseEntity<Void> revokeTeamRepo(
      @RequestHeader(AUTHORIZATION) final String authHeader,
      @PathVariable final String teamSlug,
      @PathVariable final String repoName) {

    this.panelAuth.authenticateAdmin(authHeader);

    this.teamService.revokeRepo(teamSlug, repoName);

    return ResponseEntities.noContent();
  }

  @PutMapping(ALL_REPOS)
  public TeamInfo grantTeamAllRepos(
      @RequestHeader(AUTHORIZATION) final String authHeader,
      @PathVariable final String teamSlug,
      @Valid @RequestBody final TeamRepoForm form) {

    this.panelAuth.authenticateAdmin(authHeader);

    return this.teamService.grantAllRepos(teamSlug, form);
  }

  @DeleteMapping(ALL_REPOS)
  public ResponseEntity<Void> revokeTeamAllRepos(
      @RequestHeader(AUTHORIZATION) final String authHeader, @PathVariable final String teamSlug) {

    this.panelAuth.authenticateAdmin(authHeader);

    this.teamService.revokeAllRepos(teamSlug);

    return ResponseEntities.noContent();
  }
}
