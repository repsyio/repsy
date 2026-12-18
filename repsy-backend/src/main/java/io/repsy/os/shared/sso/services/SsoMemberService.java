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

import io.repsy.core.error_handling.exceptions.ItemAlreadyExistException;
import io.repsy.core.error_handling.exceptions.ItemNotFoundException;
import io.repsy.os.generated.model.UserResponse;
import io.repsy.os.shared.audit.constants.AuditActions;
import io.repsy.os.shared.audit.constants.AuditDetailKeys;
import io.repsy.os.shared.audit.constants.AuditTargetTypes;
import io.repsy.os.shared.audit.dtos.AuditTarget;
import io.repsy.os.shared.audit.services.AuditEventService;
import io.repsy.os.shared.constants.ErrorConstants;
import io.repsy.os.shared.sso.events.SsoUserSuspendedEvent;
import io.repsy.os.shared.token.services.PersonalAccessTokenService;
import io.repsy.os.shared.user.entities.User;
import io.repsy.os.shared.user.mappers.UserMapper;
import io.repsy.os.shared.user.repositories.UserRepository;
import io.repsy.os.shared.user.utils.UserSsoUtils;
import io.repsy.protocols.shared.constants.ProtocolErrorCodes;
import java.time.Clock;
import java.util.Map;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Suspends, reactivates and releases the users that the SSO connection manages (RPS-2933), ADMIN
 * only; the OS counterpart of Repsy Cloud's organization members (RPS-2862).
 *
 * <p>A suspension ends the user's sessions ({@code token_version}, which also ends its protocol
 * JWTs), revokes every token it holds (personal, the CLI's and connected applications') and refuses
 * its next sign-in, SSO or password, with {@code ssoAccountSuspended} until it is reactivated. What
 * the access rules gave it is taken away by the listeners of {@link SsoUserSuspendedEvent}. A
 * release makes the user a local one again: no longer held to SSO, its tokens no longer capped.
 */
@Service
@RequiredArgsConstructor
public class SsoMemberService {

  private final UserRepository userRepository;
  private final UserMapper userMapper;
  private final PersonalAccessTokenService tokenService;
  private final AuditEventService auditEventService;
  private final ApplicationEventPublisher eventPublisher;

  private Clock clock = Clock.systemUTC();

  void setClock(final Clock clock) {
    this.clock = clock;
  }

  /**
   * Suspends a user the connection manages; suspending a suspended user changes nothing.
   *
   * @throws ItemAlreadyExistException (409 {@code ssoMemberNotManaged}) for any other user
   */
  @Transactional
  public UserResponse suspend(final UUID userId) {

    final var user = this.requireUser(userId);

    if (!UserSsoUtils.isManaged(user)) {
      throw new ItemAlreadyExistException(ProtocolErrorCodes.SSO_MEMBER_NOT_MANAGED);
    }

    if (user.getSuspendedAt() == null) {
      user.setSuspendedAt(this.clock.instant());
      user.revokeRefreshTokens();
      this.userRepository.save(user);

      final var revoked = this.tokenService.revokeAll(user.getId());

      this.eventPublisher.publishEvent(new SsoUserSuspendedEvent(user.getId()));

      this.audit(AuditActions.SSO_MEMBER_SUSPEND, user, Map.of(AuditDetailKeys.COUNT, revoked));
    }

    return this.userMapper.toUserResponseDto(user);
  }

  /** Lets a suspended user sign in again; a user that is not suspended is left as it is. */
  @Transactional
  public UserResponse reactivate(final UUID userId) {

    final var user = this.requireUser(userId);

    if (user.getSuspendedAt() != null) {
      user.setSuspendedAt(null);
      this.userRepository.save(user);

      this.audit(AuditActions.SSO_MEMBER_REACTIVATE, user, Map.of());
    }

    return this.userMapper.toUserResponseDto(user);
  }

  /**
   * Turns a user the connection manages back into a local one. Its SSO identity stays, so it can
   * still sign in through SSO; a user SSO made has no password until an ADMIN resets it.
   *
   * @throws ItemAlreadyExistException (409 {@code ssoMemberNotManaged}) for a local user
   */
  @Transactional
  public UserResponse release(final UUID userId) {

    final var user = this.requireUser(userId);

    if (user.getSsoConnectionId() == null) {
      throw new ItemAlreadyExistException(ProtocolErrorCodes.SSO_MEMBER_NOT_MANAGED);
    }

    user.setSsoConnectionId(null);
    this.userRepository.save(user);

    this.audit(AuditActions.SSO_MEMBER_RELEASE, user, Map.of());

    return this.userMapper.toUserResponseDto(user);
  }

  private User requireUser(final UUID userId) {
    return this.userRepository
        .findById(userId)
        .orElseThrow(() -> new ItemNotFoundException(ErrorConstants.USER_NOT_FOUND));
  }

  private void audit(final String action, final User user, final Map<String, ?> details) {
    this.auditEventService.record(
        action, AuditTarget.of(AuditTargetTypes.USER, user.getUsername()), details);
  }
}
