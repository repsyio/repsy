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
import io.repsy.libs.sso.SsoClaims;
import io.repsy.os.generated.model.SsoProtocol;
import io.repsy.os.shared.audit.constants.AuditActions;
import io.repsy.os.shared.audit.constants.AuditDetailKeys;
import io.repsy.os.shared.audit.constants.AuditTargetTypes;
import io.repsy.os.shared.audit.dtos.AuditActor;
import io.repsy.os.shared.audit.dtos.AuditTarget;
import io.repsy.os.shared.audit.services.AuditEventService;
import io.repsy.os.shared.constants.ErrorConstants;
import io.repsy.os.shared.sso.constants.SsoConstants;
import io.repsy.os.shared.sso.dtos.SsoLoginException;
import io.repsy.os.shared.sso.dtos.SsoSignInOutcome;
import io.repsy.os.shared.sso.entities.SsoConnection;
import io.repsy.os.shared.sso.entities.SsoHandoffCode;
import io.repsy.os.shared.sso.entities.SsoIdentity;
import io.repsy.os.shared.sso.entities.SsoLinkRequest;
import io.repsy.os.shared.sso.entities.SsoLoginRequest;
import io.repsy.os.shared.sso.entities.SsoSamlAssertion;
import io.repsy.os.shared.sso.repositories.SsoConnectionRepository;
import io.repsy.os.shared.sso.repositories.SsoHandoffCodeRepository;
import io.repsy.os.shared.sso.repositories.SsoIdentityRepository;
import io.repsy.os.shared.sso.repositories.SsoLinkRequestRepository;
import io.repsy.os.shared.sso.repositories.SsoLoginRequestRepository;
import io.repsy.os.shared.sso.repositories.SsoSamlAssertionRepository;
import io.repsy.os.shared.sso.utils.SsoTokenUtils;
import io.repsy.os.shared.sso.utils.SsoUsernameUtils;
import io.repsy.os.shared.user.entities.User;
import io.repsy.os.shared.user.entities.UserRole;
import io.repsy.os.shared.user.repositories.ReservedUsernameRepository;
import io.repsy.os.shared.user.repositories.UserRepository;
import io.repsy.protocols.shared.constants.ProtocolErrorCodes;
import java.time.Clock;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.IntStream;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The rows of an SSO sign-in (RPS-2931): the started request, the user the IdP's person signs in
 * to, the hand-off code and the link request. The IdP is never called here, so no transaction waits
 * on it.
 *
 * <p>Which user a callback signs in to (decisions 4 and 6 of RPS-2928):
 *
 * <ul>
 *   <li>a subject the connection knows signs in to its user;
 *   <li>an address outside a non-empty allowed-domain list is refused ({@code
 *       ssoDomainNotAllowed});
 *   <li>a new subject whose username (from {@code preferred_username} or the address) is free gets
 *       a new user (JIT): role USER, no password, managed by the connection;
 *   <li>a new subject whose username an existing user holds is never linked by the name alone: the
 *       user signs in once with its password and finishes the link ({@code ssoLinkRequired}).
 * </ul>
 *
 * An ADMIN is never managed, so it keeps its password as the break-glass (decision 7). Every
 * sign-in applies the access rules of the connection ({@link SsoAccessRuleService#apply}).
 */
@Service
@RequiredArgsConstructor
public class SsoLoginTxService {

  private final SsoConnectionRepository connectionRepository;
  private final SsoLoginRequestRepository requestRepository;
  private final SsoHandoffCodeRepository handoffRepository;
  private final SsoLinkRequestRepository linkRepository;
  private final SsoIdentityRepository identityRepository;
  private final SsoSamlAssertionRepository samlAssertionRepository;
  private final UserRepository userRepository;
  private final ReservedUsernameRepository reservedUsernameRepository;
  private final AuditEventService auditEventService;
  private final SsoAccessRuleService accessRuleService;

  private Clock clock = Clock.systemUTC();

  void setClock(final Clock clock) {
    this.clock = clock;
  }

  /** Stores a started sign-in; the state and the nonce only as their hash. */
  @Transactional
  public void saveRequest(
      final SsoConnection connection,
      final String state,
      final String nonce,
      final String codeVerifier,
      final String redirectUri,
      final @Nullable String returnUrl) {

    final var request = new SsoLoginRequest();
    request.setConnectionId(connection.getId());
    request.setStateHash(SsoTokenUtils.hash(state));
    request.setNonceHash(SsoTokenUtils.hash(nonce));
    request.setCodeVerifier(codeVerifier);
    request.setRedirectUri(redirectUri);
    request.setReturnUrl(returnUrl);
    request.setExpiresAt(this.clock.instant().plus(SsoConstants.REQUEST_TTL));
    this.requestRepository.save(request);
  }

  /** The started sign-in of {@code state}, used up: a state works once and for 10 minutes. */
  @Transactional
  public Optional<SsoLoginRequest> consumeRequest(final String state) {

    final var request = this.requestRepository.findByStateHash(SsoTokenUtils.hash(state));

    request.ifPresent(this.requestRepository::delete);

    return request.filter(r -> r.getExpiresAt().isAfter(this.clock.instant()));
  }

  @Transactional(readOnly = true)
  public Optional<SsoConnection> findConnection(final UUID connectionId) {
    return this.connectionRepository.findById(connectionId);
  }

  /** Finds or makes the user the IdP's person signs in to; see the class comment. */
  @Transactional
  public SsoSignInOutcome signIn(final SsoConnection connection, final SsoClaims claims) {

    checkDomain(connection, claims.email());

    final var identity =
        this.identityRepository.findByConnectionIdAndSubject(connection.getId(), claims.subject());

    if (identity.isPresent()) {
      identity.get().setEmail(claims.email());
      identity.get().setLastLoginAt(this.clock.instant());
      return this.signedIn(connection, claims, this.requireUser(identity.get().getUserId()));
    }

    final var base = SsoUsernameUtils.base(claims.preferredUsername(), claims.email());
    final var holder = this.userRepository.findByUsername(base);

    if (holder.isPresent()
        && !this.identityRepository.existsByConnectionIdAndUserId(
            connection.getId(), holder.get().getId())) {
      return SsoSignInOutcome.linkRequired(this.createLink(connection, claims, holder.get()));
    }

    return this.register(connection, claims, base);
  }

  /** A one-time code for the panel, which exchanges it for the user's tokens. */
  @Transactional
  public String createHandoff(final UUID userId) {

    final var code = SsoTokenUtils.generate(SsoConstants.HANDOFF_PREFIX);
    final var handoff = new SsoHandoffCode();
    handoff.setCodeHash(SsoTokenUtils.hash(code));
    handoff.setUserId(userId);
    handoff.setExpiresAt(this.clock.instant().plus(SsoConstants.HANDOFF_TTL));
    this.handoffRepository.save(handoff);

    return code;
  }

  /** The user of a hand-off code, used up: a code works once and for 60 seconds. */
  @Transactional
  public UUID consumeHandoff(final String code) {

    final var handoff = this.handoffRepository.findByCodeHash(SsoTokenUtils.hash(code));

    handoff.ifPresent(this.handoffRepository::delete);

    return handoff
        .filter(h -> h.getExpiresAt().isAfter(this.clock.instant()))
        .map(SsoHandoffCode::getUserId)
        .orElseThrow(() -> new BadRequestException(ProtocolErrorCodes.SSO_HANDOFF_INVALID));
  }

  /**
   * Finishes a link request (decision 6): the caller signed in to the user the request names, so
   * the SSO identity is linked to it. The user is then managed by the connection, unless it is an
   * ADMIN.
   */
  @Transactional
  public void link(final UUID callerId, final String token) {

    final var request =
        this.linkRepository
            .findByTokenHash(SsoTokenUtils.hash(token))
            .filter(r -> r.getExpiresAt().isAfter(this.clock.instant()))
            .filter(r -> r.getUserId().equals(callerId))
            .orElseThrow(() -> new BadRequestException(ProtocolErrorCodes.SSO_LINK_INVALID));
    final var connection =
        this.connectionRepository
            .findById(request.getConnectionId())
            .orElseThrow(() -> new BadRequestException(ProtocolErrorCodes.SSO_LINK_INVALID));
    final var user =
        this.userRepository
            .findById(callerId)
            .orElseThrow(() -> new BadRequestException(ProtocolErrorCodes.SSO_LINK_INVALID));

    this.linkRepository.delete(request);

    if (this.identityRepository
        .findByConnectionIdAndSubject(connection.getId(), request.getSubject())
        .isEmpty()) {
      this.createIdentity(connection, request.getSubject(), request.getEmail(), user);
    }

    if (user.getRole() != UserRole.ADMIN) {
      user.setSsoConnectionId(connection.getId());
    }

    this.auditEventService.record(
        AuditActions.SSO_IDENTITY_LINK,
        AuditTarget.of(AuditTargetTypes.USER, user.getUsername()),
        Map.of(AuditDetailKeys.METHOD, methodOf(connection)));
  }

  /**
   * Records a SAML assertion as used until it expires; false when it was used already. The unique
   * hash stops a second sign-in that races this one.
   */
  @Transactional
  public boolean claimAssertion(final String assertionId, final Instant expiresAt) {

    final var hash = SsoTokenUtils.hash(assertionId);

    if (this.samlAssertionRepository.existsByAssertionHash(hash)) {
      return false;
    }

    final var assertion = new SsoSamlAssertion();
    assertion.setAssertionHash(hash);
    assertion.setExpiresAt(expiresAt);
    this.samlAssertionRepository.saveAndFlush(assertion);

    return true;
  }

  /** Deletes the expired requests, codes, link requests and SAML assertions. */
  @Transactional
  public void purgeExpired() {

    final var now = this.clock.instant();

    this.requestRepository.deleteExpired(now);
    this.samlAssertionRepository.deleteExpired(now);
    this.handoffRepository.deleteExpired(now);
    this.linkRepository.deleteExpired(now);
  }

  private SsoSignInOutcome register(
      final SsoConnection connection, final SsoClaims claims, final String base) {

    final var username =
        IntStream.rangeClosed(1, SsoUsernameUtils.MAX_CANDIDATES)
            .mapToObj(n -> SsoUsernameUtils.candidate(base, n))
            .filter(this::isFree)
            .findFirst()
            .orElseThrow(
                () -> new SsoLoginException(ErrorConstants.USERNAME_IN_USE, "no free username"));

    final var user = new User();
    user.setUsername(username);
    user.setRole(UserRole.USER);
    user.setSsoConnectionId(connection.getId());
    final var saved = this.userRepository.saveAndFlush(user);

    this.createIdentity(connection, claims.subject(), claims.email(), saved);

    this.auditEventService.recordAs(
        actorOf(saved),
        AuditActions.USER_CREATE,
        AuditTarget.of(AuditTargetTypes.USER, saved.getUsername()),
        Map.of(
            AuditDetailKeys.ROLE,
            UserRole.USER.name(),
            AuditDetailKeys.METHOD,
            methodOf(connection)));

    return this.signedIn(connection, claims, saved);
  }

  /** The audit {@code method} of a sign-in through {@code connection}. */
  public static String methodOf(final SsoConnection connection) {
    return connection.getProtocol() == SsoProtocol.SAML
        ? SsoConstants.METHOD_SAML
        : SsoConstants.METHOD_OIDC;
  }

  private boolean isFree(final String username) {
    return !this.userRepository.existsByUsername(username)
        && !this.reservedUsernameRepository.existsByUsernameIgnoreCase(username);
  }

  /**
   * Signs {@code user} in: its team memberships and ADMIN role that access rules made follow the
   * rules first (RPS-2934), so the tokens of this sign-in carry the role they give.
   */
  private SsoSignInOutcome signedIn(
      final SsoConnection connection, final SsoClaims claims, final User user) {

    // RPS-2933: a suspended user is refused until an ADMIN reactivates it.
    if (user.getSuspendedAt() != null) {
      throw new SsoLoginException(ProtocolErrorCodes.SSO_ACCOUNT_SUSPENDED, "suspended user");
    }

    this.accessRuleService.apply(connection, user, claims.groups());
    user.setLastLoginAt(this.clock.instant());

    this.auditEventService.recordAs(
        actorOf(user),
        AuditActions.AUTH_LOGIN,
        AuditTarget.of(AuditTargetTypes.SESSION, user.getUsername()),
        Map.of(AuditDetailKeys.METHOD, methodOf(connection)));

    return SsoSignInOutcome.signedIn(user.getId());
  }

  private String createLink(
      final SsoConnection connection, final SsoClaims claims, final User user) {

    final var token = SsoTokenUtils.generate(SsoConstants.LINK_PREFIX);
    final var request = new SsoLinkRequest();
    request.setTokenHash(SsoTokenUtils.hash(token));
    request.setConnectionId(connection.getId());
    request.setSubject(claims.subject());
    request.setEmail(claims.email());
    request.setUserId(user.getId());
    request.setExpiresAt(this.clock.instant().plus(SsoConstants.LINK_TTL));
    this.linkRepository.save(request);

    return token;
  }

  private void createIdentity(
      final SsoConnection connection, final String subject, final String email, final User user) {

    final Instant now = this.clock.instant();
    final var identity = new SsoIdentity();
    identity.setConnectionId(connection.getId());
    identity.setSubject(subject);
    identity.setUserId(user.getId());
    identity.setEmail(email);
    identity.setCreatedAt(now);
    identity.setLastLoginAt(now);
    this.identityRepository.save(identity);
  }

  private User requireUser(final UUID userId) {
    return this.userRepository
        .findById(userId)
        .orElseThrow(() -> new SsoLoginException(ProtocolErrorCodes.SSO_LINK_INVALID, "no user"));
  }

  private static void checkDomain(final SsoConnection connection, final String email) {

    final var allowed = SsoConnectionService.domainsOf(connection);
    final var domain = email.substring(email.lastIndexOf('@') + 1);

    if (!allowed.isEmpty() && !allowed.contains(domain)) {
      throw new SsoLoginException(ProtocolErrorCodes.SSO_DOMAIN_NOT_ALLOWED, "domain " + domain);
    }
  }

  private static AuditActor actorOf(final User user) {
    return AuditActor.user(user.getId(), user.getUsername());
  }
}
