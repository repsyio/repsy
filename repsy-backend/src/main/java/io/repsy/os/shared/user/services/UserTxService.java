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
package io.repsy.os.shared.user.services;

import io.repsy.core.error_handling.exceptions.AccessNotAllowedException;
import io.repsy.core.error_handling.exceptions.BadRequestException;
import io.repsy.core.error_handling.exceptions.ItemAlreadyExistException;
import io.repsy.core.error_handling.exceptions.ItemNotFoundException;
import io.repsy.core.error_handling.exceptions.UnAuthorizedException;
import io.repsy.core.web.utils.LikePatterns;
import io.repsy.os.generated.model.UserCreateForm;
import io.repsy.os.generated.model.UserResponse;
import io.repsy.os.generated.model.UserUpdateForm;
import io.repsy.os.shared.audit.constants.AuditActions;
import io.repsy.os.shared.audit.constants.AuditDetailKeys;
import io.repsy.os.shared.audit.constants.AuditTargetTypes;
import io.repsy.os.shared.audit.dtos.AuditTarget;
import io.repsy.os.shared.audit.services.AuditEventService;
import io.repsy.os.shared.constants.ErrorConstants;
import io.repsy.os.shared.user.contracts.SsoRequirement;
import io.repsy.os.shared.user.dtos.UserInfo;
import io.repsy.os.shared.user.entities.GrantSource;
import io.repsy.os.shared.user.entities.User;
import io.repsy.os.shared.user.entities.UserRole;
import io.repsy.os.shared.user.mappers.UserMapper;
import io.repsy.os.shared.user.repositories.UserRepository;
import io.repsy.os.shared.user.utils.PasswordGeneratorUtils;
import io.repsy.os.shared.user.utils.UserSsoUtils;
import io.repsy.protocols.shared.auth.PasswordHasher;
import io.repsy.protocols.shared.constants.ProtocolErrorCodes;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Slf4j
@Service
@Transactional(readOnly = true)
@RequiredArgsConstructor
public class UserTxService {

  private final UserRepository userRepository;
  private final UserMapper userConverter;

  private @Nullable AuditEventService auditEventService;
  private @Nullable SsoRequirement ssoRequirement;

  /**
   * Setter-injected, so that the many tests that build this service by hand need no audit log
   * (RPS-2846). Without it nothing is recorded.
   */
  @Autowired(required = false)
  public void setAuditEventService(final @Nullable AuditEventService auditEventService) {
    this.auditEventService = auditEventService;
  }

  /**
   * Setter-injected for the same reason as {@link #setAuditEventService}. Without it no user is
   * held to SSO (RPS-2933).
   */
  @Autowired(required = false)
  public void setSsoRequirement(final @Nullable SsoRequirement ssoRequirement) {
    this.ssoRequirement = ssoRequirement;
  }

  /**
   * Refuses the password sign-in of a user whose password was just verified (RPS-2933): a suspended
   * user is {@code ssoAccountSuspended}, a user held to SSO {@code ssoRequired}. It is called only
   * after the password matched, so a wrong password and an unknown username keep their one answer,
   * and the person who learns that the user is held to SSO already knows its password.
   *
   * @throws AccessNotAllowedException (403) when the password may not be used
   */
  public void checkPasswordSignIn(final UserInfo user) {

    if (user.getSuspendedAt() != null) {
      throw new AccessNotAllowedException(ProtocolErrorCodes.SSO_ACCOUNT_SUSPENDED);
    }

    this.checkLocalPassword(user);
  }

  /**
   * Refuses a password change or reset of a user held to SSO (RPS-2933): its password is the
   * identity provider's.
   *
   * @throws AccessNotAllowedException (403 {@code ssoRequired}) when the user is held to SSO
   */
  public void checkLocalPassword(final UserInfo user) {

    if (this.isHeldToSso(UserSsoUtils.isManaged(user), user.getSsoConnectionId())) {
      throw new AccessNotAllowedException(ProtocolErrorCodes.SSO_REQUIRED);
    }
  }

  private boolean isHeldToSso(final boolean managed, final @Nullable UUID connectionId) {

    final var requirement = this.ssoRequirement;

    return managed
        && connectionId != null
        && requirement != null
        && requirement.isRequired(connectionId);
  }

  private void audit(final String action, final String username, final Map<String, ?> details) {

    final var audit = this.auditEventService;

    if (audit != null) {
      audit.record(action, AuditTarget.of(AuditTargetTypes.USER, username), details);
    }
  }

  @Transactional
  public UserInfo create(final String username, final UserRole role, final String hash) {

    if (this.userRepository.existsByUsername(username)) {
      throw new BadRequestException(ErrorConstants.USERNAME_IN_USE);
    }

    final var user = new User();
    user.setUsername(username);
    user.setRole(role);
    user.setHash(hash);

    // The id is application-generated, so save() defers the INSERT; flush it so the
    // @CreationTimestamp value is populated before the entity is mapped to the result.
    final var savedUser = this.userRepository.saveAndFlush(user);

    return this.userConverter.toUserInfo(savedUser);
  }

  public UserInfo getUserByUsername(final String username) {
    return this.userConverter.toUserInfo(this.findUserByUsername(username));
  }

  public UserInfo getUserById(final UUID userId) {
    return this.userConverter.toUserInfo(this.findUserById(userId));
  }

  /**
   * Resolves the principal of a token that has already been verified. A principal that no longer
   * exists (deleted, or never existed) is an authentication failure, not a missing resource, so it
   * fails with {@code unAuthorized} and the client re-authenticates.
   */
  public UserInfo getAuthenticatedUserByUsername(final String username) {
    return this.findUserInfoByUsername(username)
        .orElseThrow(() -> new UnAuthorizedException(ProtocolErrorCodes.UN_AUTHORIZED));
  }

  /** Same as {@link #getAuthenticatedUserByUsername(String)}, for tokens that carry a user id. */
  public UserInfo getAuthenticatedUserById(final UUID userId) {
    return this.userRepository
        .findById(userId)
        .map(this.userConverter::toUserInfo)
        .orElseThrow(() -> new UnAuthorizedException(ProtocolErrorCodes.UN_AUTHORIZED));
  }

  public Optional<UserInfo> findUserInfoById(final UUID userId) {
    return this.userRepository.findById(userId).map(this.userConverter::toUserInfo);
  }

  public Optional<UserInfo> findUserInfoByUsername(final String username) {
    return this.userRepository.findByUsername(username).map(this.userConverter::toUserInfo);
  }

  public boolean existsByUsername(final String username) {
    return this.userRepository.existsByUsername(username);
  }

  /**
   * Locks the user row for {@code userId} until the caller's transaction ends and tells whether it
   * is still there (RPS-1152). Call it inside the caller's own transaction, right before an
   * operation that would otherwise write a row referencing the user after it has already been
   * deleted: a concurrent deletion then either waits for this transaction to finish, or has already
   * committed and leaves nothing here to find.
   */
  @Transactional
  public boolean lockUserExists(final UUID userId) {
    return this.userRepository.lockUserId(userId).isPresent();
  }

  @Transactional
  public void updateUsername(final UUID userId, final String newUsername) {
    final var user = this.findUserById(userId);
    final var previous = user.getUsername();
    user.setUsername(newUsername);
    user.revokeRefreshTokens();
    this.userRepository.save(user);

    this.audit(
        AuditActions.USER_USERNAME_CHANGE,
        newUsername,
        Map.of(AuditDetailKeys.FROM, previous, AuditDetailKeys.TO, newUsername));
  }

  @Transactional
  public void updatePassword(final UUID userId, final String newHash) {

    final var user = this.findUserById(userId);
    user.setHash(newHash);
    user.setSalt(null);
    user.revokeRefreshTokens();
    this.userRepository.save(user);
    this.audit(AuditActions.USER_PASSWORD_CHANGE, user.getUsername(), Map.of());
  }

  public Page<UserResponse> getAllUsers(final String search, final Pageable pageable) {

    return this.userRepository
        .findAllWithSearch(
            search.isBlank() ? null : LikePatterns.of("%", search.strip(), "%"), pageable)
        .map(this.userConverter::toUserResponseDto);
  }

  public long countAdmins() {
    return this.userRepository.countByRole(UserRole.ADMIN);
  }

  @Transactional
  public UserResponse createUserWithRole(final UserCreateForm dto) {
    if (this.userRepository.existsByUsername(dto.getUsername())) {
      throw new BadRequestException(ErrorConstants.USERNAME_IN_USE);
    }

    final var hash = PasswordHasher.hash(dto.getPassword());

    final var user = new User();
    user.setUsername(dto.getUsername());
    user.setHash(hash);
    user.setRole(UserRole.valueOf(dto.getRole().name()));

    // The id is application-generated, so save() defers the INSERT; flush it so the
    // @CreationTimestamp value is populated before the entity is mapped to the response.
    final var savedUser = this.userRepository.saveAndFlush(user);

    this.audit(
        AuditActions.USER_CREATE,
        savedUser.getUsername(),
        Map.of(AuditDetailKeys.ROLE, savedUser.getRole().name()));

    return this.userConverter.toUserResponseDto(savedUser);
  }

  @Transactional
  public UserResponse updateUserDetails(final UUID userId, final UserUpdateForm dto) {

    final var newRole = UserRole.valueOf(dto.getRole().name());

    final var user = this.findUserForRoleChange(userId, newRole);
    final var changes = new LinkedHashMap<String, Object>();

    if (user.getRole() != newRole) {
      changes.put(AuditDetailKeys.PREVIOUS_ROLE, user.getRole().name());
      changes.put(AuditDetailKeys.ROLE, newRole.name());
    }

    if (!user.getUsername().equals(dto.getUsername())) {
      changes.put(AuditDetailKeys.FROM, user.getUsername());
      changes.put(AuditDetailKeys.TO, dto.getUsername());

      if (this.userRepository.existsByUsername(dto.getUsername())) {
        throw new BadRequestException(ErrorConstants.USERNAME_IN_USE);
      }
      user.setUsername(dto.getUsername());
      user.revokeRefreshTokens();
    }

    if (user.getRole() != newRole) {
      // A role an ADMIN sets is never taken back by an SSO access rule (RPS-2934).
      user.setRoleSource(GrantSource.MANUAL);
    }

    user.setRole(newRole);

    if (!changes.isEmpty()) {
      this.audit(AuditActions.USER_UPDATE, user.getUsername(), changes);
    }

    return this.userConverter.toUserResponseDto(this.userRepository.save(user));
  }

  @Transactional
  public String resetUserPassword(final UUID userId) {
    final var user = this.findUserById(userId);

    if (this.isHeldToSso(UserSsoUtils.isManaged(user), user.getSsoConnectionId())) {
      throw new AccessNotAllowedException(ProtocolErrorCodes.SSO_REQUIRED);
    }

    final var newPassword = PasswordGeneratorUtils.generatePassword();

    user.setHash(PasswordHasher.hash(newPassword));
    user.setSalt(null);
    user.revokeRefreshTokens();

    this.userRepository.save(user);

    this.audit(AuditActions.USER_PASSWORD_RESET, user.getUsername(), Map.of());

    return newPassword;
  }

  @Transactional
  public void deleteUserById(final UUID userId) {
    // The admin rows are locked before the user is read and counted, so two requests that each
    // remove one of the last two admins run one after the other instead of both seeing two
    // (RPS-1101).
    final var adminCount = this.userRepository.lockIdsByRole(UserRole.ADMIN).size();
    final var user = this.findUserById(userId);

    if (user.getRole() == UserRole.ADMIN && adminCount <= 1) {
      throw new BadRequestException(ErrorConstants.CANNOT_DELETE_LAST_ADMIN_USER);
    }

    this.checkNotLastLocalAdmin(user);

    this.userRepository.delete(user);

    this.audit(
        AuditActions.USER_DELETE,
        user.getUsername(),
        Map.of(AuditDetailKeys.ROLE, user.getRole().name()));
  }

  /**
   * Replaces the hash of a user who just logged in with a hash from the current algorithm
   * (RPS-961), and clears the salt of a legacy SHA-256 hash (RPS-1615). Call it only when {@link
   * PasswordHasher#needsUpgrade} is true, and only after the password was verified against {@code
   * user}'s hash. The password is not changing, so sessions stay valid. If the password was changed
   * in the meantime the stored hash no longer matches {@code user} and nothing is written.
   *
   * <p>It runs in its own transaction: the caller may hold a read-only one (protocol facades do),
   * which could not write, and a failed upgrade must not roll the caller back.
   *
   * @param user the user as it was read for the login
   * @param password the password that was just verified against {@code user}'s hash
   */
  @Transactional(propagation = Propagation.REQUIRES_NEW)
  public void upgradePasswordHash(final UserInfo user, final String password) {

    this.userRepository.replaceHash(user.getId(), user.getHash(), PasswordHasher.hash(password));
  }

  /**
   * Records a login. It writes only the {@code last_login_at} column (RPS-1032): it runs on the
   * {@code @Async} login listener, and saving the whole entity could undo a password, role or
   * username change that committed after the row was read.
   *
   * @throws ItemNotFoundException if no user has {@code username}
   */
  @Transactional
  public void updateLastLoginAt(final String username) {
    if (this.userRepository.updateLastLoginAt(username, Instant.now()) == 0) {
      throw new ItemNotFoundException(ErrorConstants.USER_NOT_FOUND);
    }
  }

  /**
   * Reads the user whose role is about to change to {@code newRole}, and refuses a change that
   * would leave the instance without an ADMIN. It checks before any field is touched, so a rejected
   * request leaves the user unmodified.
   *
   * <p>The admin rows are locked before the user is read, so a user that a concurrent request
   * demoted or deleted while this one waited is read as it is now. A request that keeps the role
   * ADMIN can only add admins, so it does not have to queue behind the others (RPS-1101).
   */
  private User findUserForRoleChange(final UUID userId, final UserRole newRole) {

    final var mayDemote = newRole != UserRole.ADMIN;
    final var adminCount = mayDemote ? this.userRepository.lockIdsByRole(UserRole.ADMIN).size() : 0;
    final var user = this.findUserById(userId);

    if (mayDemote && user.getRole() == UserRole.ADMIN && adminCount <= 1) {
      throw new BadRequestException(ErrorConstants.CANNOT_DEMOTE_LAST_ADMIN_USER);
    }

    if (mayDemote) {
      this.checkNotLastLocalAdmin(user);
    }

    return user;
  }

  /**
   * Refuses to take away the last ADMIN with a password (RPS-2933, SSO decision 7): it is the
   * break-glass that signs in when the identity provider cannot. The caller holds the lock of the
   * ADMIN rows ({@link UserRepository#lockIdsByRole}), so two requests cannot both pass it.
   *
   * @throws ItemAlreadyExistException (409 {@code ssoLastLocalAdmin}) when {@code user} is the last
   */
  private void checkNotLastLocalAdmin(final User user) {

    if (UserSsoUtils.isLocalAdmin(user)
        && this.userRepository.countByRoleAndHashIsNotNull(UserRole.ADMIN) <= 1) {
      throw new ItemAlreadyExistException(ProtocolErrorCodes.SSO_LAST_LOCAL_ADMIN);
    }
  }

  private User findUserById(final UUID id) {
    return this.userRepository
        .findById(id)
        .orElseThrow(() -> new ItemNotFoundException(ErrorConstants.USER_NOT_FOUND));
  }

  private User findUserByUsername(final String username) {
    return this.userRepository
        .findByUsername(username)
        .orElseThrow(() -> new ItemNotFoundException(ErrorConstants.USER_NOT_FOUND));
  }
}
