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
package io.repsy.os.shared.sso.services;

import io.repsy.core.error_handling.exceptions.BadRequestException;
import io.repsy.core.error_handling.exceptions.ItemAlreadyExistException;
import io.repsy.core.error_handling.exceptions.ItemNotFoundException;
import io.repsy.os.generated.model.SsoAccessRuleForm;
import io.repsy.os.generated.model.SsoAccessRuleInfo;
import io.repsy.os.generated.model.SsoAccessRuleRole;
import io.repsy.os.shared.audit.constants.AuditActions;
import io.repsy.os.shared.audit.constants.AuditDetailKeys;
import io.repsy.os.shared.audit.constants.AuditTargetTypes;
import io.repsy.os.shared.audit.dtos.AuditTarget;
import io.repsy.os.shared.audit.services.AuditEventService;
import io.repsy.os.shared.audit.utils.AuditCallerUtils;
import io.repsy.os.shared.constants.ErrorConstants;
import io.repsy.os.shared.sso.entities.SsoAccessRule;
import io.repsy.os.shared.sso.entities.SsoConnection;
import io.repsy.os.shared.sso.events.SsoUserSuspendedEvent;
import io.repsy.os.shared.sso.repositories.SsoAccessRuleRepository;
import io.repsy.os.shared.sso.repositories.SsoConnectionRepository;
import io.repsy.os.shared.team.entities.Team;
import io.repsy.os.shared.team.entities.TeamMember;
import io.repsy.os.shared.team.repositories.TeamMemberRepository;
import io.repsy.os.shared.team.repositories.TeamRepository;
import io.repsy.os.shared.user.entities.GrantSource;
import io.repsy.os.shared.user.entities.User;
import io.repsy.os.shared.user.entities.UserRole;
import io.repsy.os.shared.user.repositories.UserRepository;
import io.repsy.protocols.shared.constants.ProtocolErrorCodes;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The access rules of the SSO connection (RPS-2934, decision 8 of RPS-2928), the OS counterpart of
 * Repsy Cloud's RPS-2863: an IdP group, or every SSO user, to a team or to the ADMIN role.
 *
 * <p>The rules take effect at each SSO sign-in ({@link #apply}), whatever the protocol: the user's
 * team memberships and ADMIN role that rules made ({@link GrantSource#SSO}) are set to match them,
 * added and removed. What an ADMIN granted by hand ({@link GrantSource#MANUAL}) is never changed,
 * and the last ADMIN, or the last ADMIN with a password (the break-glass, decision 7), is never
 * demoted. Changing or deleting a rule changes nobody at once.
 */
@Service
@RequiredArgsConstructor
public class SsoAccessRuleService {

  /** The most rules a connection has, so the list needs no paging. */
  static final int MAX_RULES = 100;

  private final SsoConnectionRepository connectionRepository;
  private final SsoAccessRuleRepository ruleRepository;
  private final TeamRepository teamRepository;
  private final TeamMemberRepository teamMemberRepository;
  private final UserRepository userRepository;
  private final AuditEventService auditEventService;

  @Transactional(readOnly = true)
  public List<SsoAccessRuleInfo> list() {

    final var rules =
        this.ruleRepository.findAllByConnectionIdOrderByIdAsc(this.requireConnection().getId());
    final var slugs = this.slugsOf(teamIdsOf(rules));

    return rules.stream().map(rule -> toInfo(rule, slugOf(slugs, rule))).toList();
  }

  @Transactional
  public SsoAccessRuleInfo create(final SsoAccessRuleForm form) {

    final var connection = this.requireConnection();
    final var target = this.targetOf(form);

    if (this.ruleRepository.countByConnectionId(connection.getId()) >= MAX_RULES) {
      throw new BadRequestException(ErrorConstants.SSO_ACCESS_RULE_LIMIT_REACHED);
    }

    final var group = groupOf(form);
    this.checkUnique(connection, null, group, target);

    final var rule = new SsoAccessRule();
    rule.setConnectionId(connection.getId());
    target.applyTo(rule, group);
    final var saved = this.ruleRepository.saveAndFlush(rule);

    this.recordAudit(AuditActions.SSO_ACCESS_RULE_CREATE, saved, target.slug());

    return toInfo(saved, target.slug());
  }

  @Transactional
  public SsoAccessRuleInfo update(final UUID ruleId, final SsoAccessRuleForm form) {

    final var connection = this.requireConnection();
    final var rule = this.requireRule(connection, ruleId);
    final var target = this.targetOf(form);
    final var group = groupOf(form);

    this.checkUnique(connection, ruleId, group, target);

    target.applyTo(rule, group);
    final var saved = this.ruleRepository.saveAndFlush(rule);

    this.recordAudit(AuditActions.SSO_ACCESS_RULE_UPDATE, saved, target.slug());

    return toInfo(saved, target.slug());
  }

  @Transactional
  public void delete(final UUID ruleId) {

    final var connection = this.requireConnection();
    final var rule = this.requireRule(connection, ruleId);
    final var slug = slugOf(this.slugsOf(teamIdsOf(List.of(rule))), rule);

    // The memberships it made keep their row; the next sign-in takes them back (sso_rule_id is set
    // to NULL by the foreign key).
    this.ruleRepository.delete(rule);
    this.ruleRepository.flush();

    this.recordAudit(AuditActions.SSO_ACCESS_RULE_DELETE, rule, slug);
  }

  /**
   * Sets the team memberships and the ADMIN role that rules made for {@code user} to the rules of
   * {@code connection} that match {@code groups}; a rule of no group matches every user. Called in
   * the transaction of an SSO sign-in (OIDC and SAML), before its {@code auth.login} event. Its
   * events are the system's, with the rule in {@code details.rule}.
   */
  @Transactional
  public void apply(final SsoConnection connection, final User user, final List<String> groups) {

    final Set<String> memberOf = new HashSet<>(groups);
    final var ruleByTeam = new LinkedHashMap<UUID, UUID>();
    UUID adminRule = null;

    for (final var rule :
        this.ruleRepository.findAllByConnectionIdOrderByIdAsc(connection.getId())) {
      if (rule.getGroupName() != null && !memberOf.contains(rule.getGroupName())) {
        continue;
      }
      if (rule.getTeamId() != null) {
        ruleByTeam.putIfAbsent(rule.getTeamId(), rule.getId());
      } else if (adminRule == null) {
        adminRule = rule.getId();
      }
    }

    final var adminRuleId = adminRule;

    AuditCallerUtils.runAsSystem(
        () -> {
          this.applyTeams(user, ruleByTeam);
          this.applyAdmin(user, adminRuleId);
        });
  }

  /**
   * Takes back what the rules gave a user an ADMIN suspended (RPS-2933): its rule-made team
   * memberships and its rule-made ADMIN role, as a sign-in that matches no rule would. Runs in the
   * suspension's transaction; a membership or role granted by hand is kept.
   */
  @EventListener
  public void onSsoUserSuspended(final SsoUserSuspendedEvent event) {

    this.userRepository
        .findById(event.userId())
        .ifPresent(
            user ->
                AuditCallerUtils.runAsSystem(
                    () -> {
                      this.applyTeams(user, Map.of());
                      this.applyAdmin(user, null);
                    }));
  }

  private void applyTeams(final User user, final Map<UUID, UUID> ruleByTeam) {

    final var memberships = this.teamMemberRepository.findByUserId(user.getId());
    final var teamIds = new HashSet<UUID>(ruleByTeam.keySet());
    memberships.forEach(m -> teamIds.add(m.getTeamId()));
    final var slugs = this.slugsOf(teamIds);
    final var held = new HashSet<UUID>();

    for (final var membership : memberships) {
      held.add(membership.getTeamId());

      if (membership.getSource() != GrantSource.SSO) {
        continue;
      }

      final var ruleId = ruleByTeam.get(membership.getTeamId());

      if (ruleId != null) {
        membership.setSsoRuleId(ruleId);
      } else {
        this.removeMembership(user, membership, slugs.getOrDefault(membership.getTeamId(), ""));
      }
    }

    ruleByTeam.forEach(
        (teamId, ruleId) -> {
          if (!held.contains(teamId) && slugs.containsKey(teamId)) {
            this.addMembership(user, teamId, slugs.get(teamId), ruleId);
          }
        });
  }

  private void addMembership(
      final User user, final UUID teamId, final String slug, final UUID ruleId) {

    final var membership = new TeamMember();
    membership.setTeamId(teamId);
    membership.setUserId(user.getId());
    membership.setSource(GrantSource.SSO);
    membership.setSsoRuleId(ruleId);
    this.teamMemberRepository.saveAndFlush(membership);

    this.auditEventService.record(
        AuditActions.TEAM_MEMBER_ADD,
        AuditTarget.of(AuditTargetTypes.TEAM, slug),
        Map.of(
            AuditDetailKeys.MEMBER, user.getUsername(), AuditDetailKeys.RULE, ruleId.toString()));
  }

  private void removeMembership(final User user, final TeamMember membership, final String slug) {

    final var ruleId = membership.getSsoRuleId();

    this.teamMemberRepository.delete(membership);
    this.teamMemberRepository.flush();

    this.auditEventService.record(
        AuditActions.TEAM_MEMBER_REMOVE,
        AuditTarget.of(AuditTargetTypes.TEAM, slug),
        Map.of(
            AuditDetailKeys.MEMBER,
            user.getUsername(),
            AuditDetailKeys.RULE,
            ruleId == null ? "" : ruleId.toString()));
  }

  private void applyAdmin(final User user, final @Nullable UUID adminRuleId) {

    if (adminRuleId != null) {
      this.promote(user, adminRuleId);
    } else if (user.getRole() == UserRole.ADMIN
        && user.getRoleSource() == GrantSource.SSO
        && this.mayDemote(user)) {
      user.setRole(UserRole.USER);
      user.setRoleSource(GrantSource.MANUAL);
      user.revokeRefreshTokens();
      this.recordRoleChange(user, UserRole.ADMIN, "");
    }
  }

  /** Makes a USER an ADMIN by the rule {@code ruleId}; an ADMIN stays as it is. */
  private void promote(final User user, final UUID ruleId) {

    if (user.getRole() == UserRole.USER) {
      user.setRole(UserRole.ADMIN);
      user.setRoleSource(GrantSource.SSO);
      this.recordRoleChange(user, UserRole.USER, ruleId.toString());
    }
  }

  /**
   * Whether the instance keeps an ADMIN, and an ADMIN with a password, without {@code user}. The
   * ADMIN rows are locked first, as every demotion does (RPS-1101).
   */
  private boolean mayDemote(final User user) {

    final var admins = this.userRepository.lockIdsByRole(UserRole.ADMIN).size();

    if (admins <= 1) {
      return false;
    }

    return user.getHash() == null
        || this.userRepository.countByRoleAndHashIsNotNull(UserRole.ADMIN) > 1;
  }

  private void recordRoleChange(final User user, final UserRole previous, final String rule) {

    this.auditEventService.record(
        AuditActions.USER_UPDATE,
        AuditTarget.of(AuditTargetTypes.USER, user.getUsername()),
        Map.of(
            AuditDetailKeys.PREVIOUS_ROLE,
            previous.name(),
            AuditDetailKeys.ROLE,
            user.getRole().name(),
            AuditDetailKeys.RULE,
            rule));
  }

  private SsoConnection requireConnection() {

    return this.connectionRepository
        .findFirstBy()
        .orElseThrow(() -> new ItemNotFoundException(ErrorConstants.SSO_CONNECTION_NOT_FOUND));
  }

  private SsoAccessRule requireRule(final SsoConnection connection, final UUID ruleId) {

    return this.ruleRepository
        .findByIdAndConnectionId(ruleId, connection.getId())
        .orElseThrow(() -> new ItemNotFoundException(ErrorConstants.SSO_ACCESS_RULE_NOT_FOUND));
  }

  /** The team or the role of a form: exactly one of the two, else {@code validationError}. */
  private Target targetOf(final SsoAccessRuleForm form) {

    final var teamSlug = form.getTeam() == null ? "" : form.getTeam().strip();
    final var role = form.getRole();

    if (teamSlug.isEmpty() == (role == null)) {
      throw new BadRequestException(ProtocolErrorCodes.VALIDATION_ERROR);
    }

    if (role != null) {
      return new Target(null, null, UserRole.valueOf(role.name()));
    }

    final var team =
        this.teamRepository
            .findBySlug(teamSlug)
            .orElseThrow(() -> new ItemNotFoundException(ErrorConstants.TEAM_NOT_FOUND));

    return new Target(team.getId(), team.getSlug(), null);
  }

  private void checkUnique(
      final SsoConnection connection,
      final @Nullable UUID ruleId,
      final @Nullable String group,
      final Target target) {

    final var taken =
        this.ruleRepository.findAllByConnectionIdOrderByIdAsc(connection.getId()).stream()
            .filter(other -> !other.getId().equals(ruleId))
            .anyMatch(
                other ->
                    Objects.equals(other.getGroupName(), group)
                        && Objects.equals(other.getTeamId(), target.teamId())
                        && other.getRole() == target.role());

    if (taken) {
      throw new ItemAlreadyExistException(ErrorConstants.SSO_ACCESS_RULE_EXISTS);
    }
  }

  /** The slugs of the teams of {@code teamIds} that exist. */
  private Map<UUID, String> slugsOf(final Collection<UUID> teamIds) {

    if (teamIds.isEmpty()) {
      return Map.of();
    }

    return this.teamRepository.findAllById(teamIds).stream()
        .collect(Collectors.toMap(Team::getId, Team::getSlug));
  }

  private void recordAudit(
      final String action, final SsoAccessRule rule, final @Nullable String teamSlug) {

    final var details = new HashMap<String, Object>();
    details.put(AuditDetailKeys.RULE, rule.getId().toString());
    details.put(AuditDetailKeys.GROUP, Objects.requireNonNullElse(rule.getGroupName(), ""));

    if (rule.getRole() != null) {
      details.put(AuditDetailKeys.ROLE, rule.getRole().name());
    } else {
      details.put(AuditDetailKeys.TEAM, Objects.requireNonNullElse(teamSlug, ""));
    }

    this.auditEventService.record(
        action,
        AuditTarget.of(AuditTargetTypes.SSO_CONNECTION, SsoConnectionService.TARGET_NAME),
        Map.copyOf(details));
  }

  private static Set<UUID> teamIdsOf(final List<SsoAccessRule> rules) {

    final var teamIds = new HashSet<UUID>();

    for (final var rule : rules) {
      final var teamId = rule.getTeamId();
      if (teamId != null) {
        teamIds.add(teamId);
      }
    }

    return teamIds;
  }

  private static @Nullable String slugOf(final Map<UUID, String> slugs, final SsoAccessRule rule) {
    return rule.getTeamId() == null ? null : slugs.get(rule.getTeamId());
  }

  private static @Nullable String groupOf(final SsoAccessRuleForm form) {

    final var group = form.getGroup();

    return group == null || group.isBlank() ? null : group.strip();
  }

  private static SsoAccessRuleInfo toInfo(final SsoAccessRule rule, final @Nullable String slug) {

    return SsoAccessRuleInfo.builder()
        .id(rule.getId())
        .group(rule.getGroupName())
        .team(slug)
        .role(rule.getRole() == null ? null : SsoAccessRuleRole.valueOf(rule.getRole().name()))
        .createdAt(rule.getCreatedAt())
        .updatedAt(rule.getUpdatedAt())
        .build();
  }

  /** What a rule gives: a team (its id and slug) or a role. */
  private record Target(@Nullable UUID teamId, @Nullable String slug, @Nullable UserRole role) {

    void applyTo(final SsoAccessRule rule, final @Nullable String group) {
      rule.setGroupName(group);
      rule.setTeamId(this.teamId);
      rule.setRole(this.role);
    }
  }
}
