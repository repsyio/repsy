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

import io.repsy.core.error_handling.exceptions.ItemAlreadyExistException;
import io.repsy.core.error_handling.exceptions.ItemNotFoundException;
import io.repsy.os.generated.model.TeamForm;
import io.repsy.os.generated.model.TeamInfo;
import io.repsy.os.generated.model.TeamItem;
import io.repsy.os.generated.model.TeamMemberItem;
import io.repsy.os.generated.model.TeamRepoForm;
import io.repsy.os.generated.model.TeamRepoItem;
import io.repsy.os.generated.model.TeamUpdateForm;
import io.repsy.os.shared.audit.constants.AuditActions;
import io.repsy.os.shared.audit.constants.AuditDetailKeys;
import io.repsy.os.shared.audit.constants.AuditTargetTypes;
import io.repsy.os.shared.audit.dtos.AuditTarget;
import io.repsy.os.shared.audit.services.AuditEventService;
import io.repsy.os.shared.constants.ErrorConstants;
import io.repsy.os.shared.repo.dtos.RepoInfo;
import io.repsy.os.shared.repo.services.RepoTxService;
import io.repsy.os.shared.team.dtos.TeamRepoListItem;
import io.repsy.os.shared.team.entities.Team;
import io.repsy.os.shared.team.entities.TeamMember;
import io.repsy.os.shared.team.entities.TeamRepo;
import io.repsy.os.shared.team.repositories.TeamMemberRepository;
import io.repsy.os.shared.team.repositories.TeamRepoRepository;
import io.repsy.os.shared.team.repositories.TeamRepository;
import io.repsy.os.shared.user.entities.GrantSource;
import io.repsy.os.shared.user.entities.User;
import io.repsy.os.shared.user.repositories.UserRepository;
import io.repsy.protocols.shared.constants.ProtocolErrorCodes;
import java.time.Instant;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The teams of the instance (RPS-2877), the OS counterpart of Repsy Cloud's {@code OrgTeamService}:
 * every user reads them, an ADMIN changes them (the controller checks the role). A team holds users
 * of the instance and grants them a permission on repositories; the grants join the resolution of
 * {@code ProtocolAuthService} through {@link TeamGrantService}.
 */
@Service
@RequiredArgsConstructor
public class TeamService {

  /** A run of characters that are not a lower-case letter or a digit. */
  private static final Pattern NOT_SLUG = Pattern.compile("[^a-z0-9]+");

  private final TeamRepository teamRepository;
  private final TeamMemberRepository teamMemberRepository;
  private final TeamRepoRepository teamRepoRepository;
  private final UserRepository userRepository;
  private final RepoTxService repoTxService;
  private final AuditEventService auditEventService;

  /** The slug of a team name: lower case, every run of other characters one {@code -}. */
  static String slugOf(final String name) {

    final var slug = NOT_SLUG.matcher(name.strip().toLowerCase(Locale.ROOT)).replaceAll("-");
    var start = 0;
    var end = slug.length();

    while (start < end && slug.charAt(start) == '-') {
      start++;
    }

    while (end > start && slug.charAt(end - 1) == '-') {
      end--;
    }

    return slug.substring(start, end);
  }

  // Teams --------------------------------------------------------------------------------------

  @Transactional
  public TeamInfo create(final TeamForm form) {

    final var slug = this.requireFreeSlug(form.getName());

    final var team = new Team();
    team.setName(form.getName().strip());
    team.setSlug(slug);
    team.setDescription(form.getDescription());
    this.teamRepository.saveAndFlush(team);

    this.auditEventService.record(AuditActions.TEAM_CREATE, teamTarget(slug));

    return this.toInfo(team);
  }

  @Transactional(readOnly = true)
  public Page<TeamItem> list(final Pageable pageable) {

    return this.teamRepository
        .findAll(pageable)
        .map(
            t ->
                TeamItem.builder()
                    .slug(t.getSlug())
                    .name(t.getName())
                    .description(t.getDescription())
                    .allReposPermission(t.getAllReposPermission())
                    .createdAt(t.getCreatedAt())
                    .build());
  }

  @Transactional(readOnly = true)
  public TeamInfo get(final String teamSlug) {

    return this.toInfo(this.requireTeam(teamSlug));
  }

  @Transactional
  public TeamInfo update(final String teamSlug, final TeamUpdateForm form) {

    final var team = this.requireTeam(teamSlug);
    final var target = teamTarget(team.getSlug());
    final var details = new HashMap<String, Object>();
    final var name = form.getName();

    if (name != null && !name.strip().equals(team.getName())) {
      final var slug = slugOf(name);

      if (!slug.equals(team.getSlug())) {
        this.requireFreeSlug(name);
        details.put(AuditDetailKeys.FROM, team.getSlug());
        details.put(AuditDetailKeys.TO, slug);
        team.setSlug(slug);
      }

      team.setName(name.strip());
    }

    final var description = form.getDescription();

    if (description != null) {
      team.setDescription(description);
    }

    this.teamRepository.saveAndFlush(team);
    this.auditEventService.record(AuditActions.TEAM_UPDATE, target, details);

    return this.toInfo(team);
  }

  @Transactional
  public void delete(final String teamSlug) {

    final var team = this.requireTeam(teamSlug);

    // The members, the grants and the SSO access rules of the team go with it (ON DELETE CASCADE).
    this.teamRepository.delete(team);
    this.teamRepository.flush();

    this.auditEventService.record(AuditActions.TEAM_DELETE, teamTarget(team.getSlug()));
  }

  // Members ------------------------------------------------------------------------------------

  @Transactional(readOnly = true)
  public Page<TeamMemberItem> listMembers(final String teamSlug, final Pageable pageable) {

    final var team = this.requireTeam(teamSlug);

    return this.teamMemberRepository
        .findByTeamId(team.getId(), pageable)
        .map(m -> memberItem(m.username(), m.createdAt()));
  }

  /** Adds a user to the team; adding one who is in it changes nothing. */
  @Transactional
  public TeamMemberItem addMember(final String teamSlug, final String username) {

    final var team = this.requireTeam(teamSlug);
    final var user = this.requireUser(username);
    final var existing =
        this.teamMemberRepository.findByTeamIdAndUserId(team.getId(), user.getId());

    if (existing.isPresent()) {
      // An ADMIN who adds a member an SSO access rule made keeps it: a sign-in no longer removes
      // it.
      existing.get().setSource(GrantSource.MANUAL);
      existing.get().setSsoRuleId(null);
      return memberItem(user.getUsername(), existing.get().getCreatedAt());
    }

    final var member = new TeamMember();
    member.setTeamId(team.getId());
    member.setUserId(user.getId());
    this.teamMemberRepository.saveAndFlush(member);

    this.auditEventService.record(
        AuditActions.TEAM_MEMBER_ADD,
        teamTarget(team.getSlug()),
        Map.of(AuditDetailKeys.MEMBER, user.getUsername()));

    return memberItem(user.getUsername(), member.getCreatedAt());
  }

  @Transactional
  public void removeMember(final String teamSlug, final String username) {

    final var team = this.requireTeam(teamSlug);
    final var member =
        this.userRepository
            .findByUsername(username)
            .flatMap(u -> this.teamMemberRepository.findByTeamIdAndUserId(team.getId(), u.getId()))
            .orElseThrow(() -> new ItemNotFoundException(ErrorConstants.TEAM_MEMBER_NOT_FOUND));

    this.teamMemberRepository.delete(member);
    this.teamMemberRepository.flush();

    this.auditEventService.record(
        AuditActions.TEAM_MEMBER_REMOVE,
        teamTarget(team.getSlug()),
        Map.of(AuditDetailKeys.MEMBER, username));
  }

  // Repositories -------------------------------------------------------------------------------

  @Transactional(readOnly = true)
  public Page<TeamRepoItem> listRepos(final String teamSlug, final Pageable pageable) {

    final var team = this.requireTeam(teamSlug);

    return this.teamRepoRepository.findByTeamId(team.getId(), pageable).map(TeamService::repoItem);
  }

  /** Grants the team a permission on a repository, or changes it. */
  @Transactional
  public TeamRepoItem grantRepo(
      final String teamSlug, final String repoName, final TeamRepoForm form) {

    final var team = this.requireTeam(teamSlug);
    final var repo = this.requireRepo(repoName);
    final var grant =
        this.teamRepoRepository
            .findByTeamIdAndRepoId(team.getId(), repo.getId())
            .orElseGet(
                () -> {
                  final var created = new TeamRepo();
                  created.setTeamId(team.getId());
                  created.setRepoId(repo.getId());
                  return created;
                });
    final var previous = grant.getId() == null ? null : grant.getPermission();

    grant.setPermission(form.getPermission());
    this.teamRepoRepository.saveAndFlush(grant);

    final var details = new HashMap<String, Object>();
    details.put(AuditDetailKeys.PERMISSION, form.getPermission().getValue());

    if (previous != null) {
      details.put(AuditDetailKeys.PREVIOUS_PERMISSION, previous.getValue());
    }

    this.auditEventService.record(
        AuditActions.TEAM_REPO_GRANT, teamTargetInRepo(team.getSlug(), repo), details);

    return repoItem(
        new TeamRepoListItem(
            repo.getName(), grant.isCanWrite(), grant.isCanManage(), grant.getCreatedAt()));
  }

  @Transactional
  public void revokeRepo(final String teamSlug, final String repoName) {

    final var team = this.requireTeam(teamSlug);
    final var repo = this.requireRepo(repoName);
    final var grant =
        this.teamRepoRepository
            .findByTeamIdAndRepoId(team.getId(), repo.getId())
            .orElseThrow(() -> new ItemNotFoundException(ErrorConstants.TEAM_GRANT_NOT_FOUND));

    this.teamRepoRepository.delete(grant);
    this.teamRepoRepository.flush();

    this.auditEventService.record(
        AuditActions.TEAM_REPO_REVOKE,
        teamTargetInRepo(team.getSlug(), repo),
        Map.of(AuditDetailKeys.PREVIOUS_PERMISSION, grant.getPermission().getValue()));
  }

  /**
   * Grants the team a permission on every repository, those created later included, or changes it
   * (RPS-2916).
   */
  @Transactional
  public TeamInfo grantAllRepos(final String teamSlug, final TeamRepoForm form) {

    final var team = this.requireTeam(teamSlug);
    final var previous = team.getAllReposPermission();

    team.setAllReposPermission(form.getPermission());
    this.teamRepository.saveAndFlush(team);

    final var details = new HashMap<String, Object>();
    details.put(AuditDetailKeys.PERMISSION, form.getPermission().getValue());

    if (previous != null) {
      details.put(AuditDetailKeys.PREVIOUS_PERMISSION, previous.getValue());
    }

    this.auditEventService.record(
        AuditActions.TEAM_ALL_REPOS_GRANT, teamTarget(team.getSlug()), details);

    return this.toInfo(team);
  }

  /** Takes the team's permission on every repository away; its single grants stay (RPS-2916). */
  @Transactional
  public void revokeAllRepos(final String teamSlug) {

    final var team = this.requireTeam(teamSlug);
    final var previous = team.getAllReposPermission();

    if (previous == null) {
      throw new ItemNotFoundException(ErrorConstants.TEAM_GRANT_NOT_FOUND);
    }

    team.setAllReposPermission(null);
    this.teamRepository.saveAndFlush(team);

    this.auditEventService.record(
        AuditActions.TEAM_ALL_REPOS_REVOKE,
        teamTarget(team.getSlug()),
        Map.of(AuditDetailKeys.PREVIOUS_PERMISSION, previous.getValue()));
  }

  // Helpers ------------------------------------------------------------------------------------

  private static AuditTarget teamTarget(final String slug) {
    return AuditTarget.of(AuditTargetTypes.TEAM, slug);
  }

  private static AuditTarget teamTargetInRepo(final String slug, final RepoInfo repo) {
    return AuditTarget.inRepo(AuditTargetTypes.TEAM, slug, repo.getId(), repo.getName());
  }

  private static TeamMemberItem memberItem(final String username, final Instant addedAt) {
    return TeamMemberItem.builder().username(username).addedAt(addedAt).build();
  }

  private static TeamRepoItem repoItem(final TeamRepoListItem grant) {
    return TeamRepoItem.builder()
        .repoName(grant.repoName())
        .permission(TeamRepo.permissionOf(grant.canWrite(), grant.canManage()))
        .grantedAt(grant.createdAt())
        .build();
  }

  private String requireFreeSlug(final String name) {

    final var slug = slugOf(name);

    if (slug.isEmpty() || this.teamRepository.existsBySlug(slug)) {
      throw new ItemAlreadyExistException(ErrorConstants.TEAM_EXISTS);
    }

    return slug;
  }

  private Team requireTeam(final String teamSlug) {

    return this.teamRepository
        .findBySlug(teamSlug.toLowerCase(Locale.ROOT))
        .orElseThrow(() -> new ItemNotFoundException(ErrorConstants.TEAM_NOT_FOUND));
  }

  private User requireUser(final String username) {

    return this.userRepository
        .findByUsername(username)
        .orElseThrow(() -> new ItemNotFoundException(ErrorConstants.USER_NOT_FOUND));
  }

  private RepoInfo requireRepo(final String repoName) {

    return this.repoTxService
        .findRepoByName(repoName)
        .orElseThrow(() -> new ItemNotFoundException(ProtocolErrorCodes.REPO_NOT_FOUND));
  }

  private TeamInfo toInfo(final Team team) {

    return TeamInfo.builder()
        .slug(team.getSlug())
        .name(team.getName())
        .description(team.getDescription())
        .memberCount(this.teamMemberRepository.countByTeamId(team.getId()))
        .repoCount(this.teamRepoRepository.countByTeamId(team.getId()))
        .allReposPermission(team.getAllReposPermission())
        .createdAt(team.getCreatedAt())
        .build();
  }
}
