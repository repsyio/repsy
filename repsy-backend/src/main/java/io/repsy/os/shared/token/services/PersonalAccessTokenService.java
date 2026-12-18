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
package io.repsy.os.shared.token.services;

import io.repsy.core.error_handling.exceptions.AccessNotAllowedException;
import io.repsy.core.error_handling.exceptions.BadRequestException;
import io.repsy.core.error_handling.exceptions.ItemAlreadyExistException;
import io.repsy.core.error_handling.exceptions.ItemNotFoundException;
import io.repsy.core.error_handling.exceptions.UnAuthorizedException;
import io.repsy.os.generated.model.AccessTokenCreated;
import io.repsy.os.generated.model.AccessTokenForm;
import io.repsy.os.generated.model.AccessTokenInfo;
import io.repsy.os.shared.audit.constants.AuditActions;
import io.repsy.os.shared.audit.constants.AuditDetailKeys;
import io.repsy.os.shared.audit.constants.AuditTargetTypes;
import io.repsy.os.shared.audit.dtos.AuditActor;
import io.repsy.os.shared.audit.dtos.AuditTarget;
import io.repsy.os.shared.audit.services.AuditEventService;
import io.repsy.os.shared.constants.ErrorConstants;
import io.repsy.os.shared.token.dtos.PersonalAccessTokenInfo;
import io.repsy.os.shared.token.dtos.PersonalAccessTokenKind;
import io.repsy.os.shared.token.dtos.PersonalAccessTokenListItem;
import io.repsy.os.shared.token.dtos.TokenScope;
import io.repsy.os.shared.token.entities.PersonalAccessToken;
import io.repsy.os.shared.token.mappers.PersonalAccessTokenMapper;
import io.repsy.os.shared.token.repositories.PersonalAccessTokenRepository;
import io.repsy.os.shared.token.utils.TokenFactory;
import io.repsy.os.shared.token.utils.TokenHash;
import io.repsy.os.shared.user.entities.User;
import io.repsy.os.shared.user.repositories.UserRepository;
import io.repsy.os.shared.user.utils.UserSsoUtils;
import io.repsy.protocols.shared.constants.ProtocolErrorCodes;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.EnumSet;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The personal access tokens of a user: create, list, revoke, rotate, and the lookup by secret that
 * authenticating with one will need. It does not authenticate anything itself.
 */
@Service
@Transactional(readOnly = true)
public class PersonalAccessTokenService {

  /**
   * The most tokens a user can hold that have not expired. An expired token is not counted: it
   * stays in the list until its owner revokes it, but it never stands in the way of a new one.
   *
   * <p>This is a guard rail against runaway scripts. The count is checked while the user row is
   * locked exclusively for the insert, so two creates of one user are serialized and the second
   * counts the first one's row: the cap holds under concurrency, as in Cloud.
   */
  public static final int MAX_TOKENS_PER_USER = 50;

  /**
   * How long the temporary token of a CLI login lives (RPS-2039). It is fixed: there is no form
   * field for it and no refresh, the user logs in again.
   */
  public static final Duration TEMPORARY_TOKEN_LIFETIME = Duration.ofHours(24);

  /** The name of a temporary token, which nobody is asked for: it is never listed. */
  public static final String TEMPORARY_TOKEN_NAME = "Repsy CLI login";

  /**
   * How long a connector token (RPS-2660) lives after its last use: every use moves its expiration
   * date to this far ahead, so a connected application that is used keeps working, and one that is
   * forgotten stops on its own.
   */
  public static final Duration CONNECTOR_TOKEN_IDLE_LIFETIME = Duration.ofDays(90);

  /**
   * The longest a connector token lives, counted from its creation, however often it is used; then
   * the user consents again.
   */
  public static final Duration CONNECTOR_TOKEN_MAX_LIFETIME = Duration.ofDays(365);

  /**
   * How far the expiration date of a connector token must move before a use writes it, so that a
   * busy token costs at most one such write a day.
   */
  static final Duration CONNECTOR_TOKEN_RENEWAL_STEP = Duration.ofDays(1);

  /**
   * The most live connector tokens a user can hold, a guard rail of their own: they do not count
   * against {@link #MAX_TOKENS_PER_USER}.
   */
  public static final int MAX_CONNECTOR_TOKENS_PER_USER = 50;

  /** The expiry of a token created without a date, and the furthest a date can be set. */
  private static final Duration DEFAULT_EXPIRATION_DURATION = Duration.ofDays(365);

  /**
   * The same for a user that the SSO connection manages (RPS-2933, as Repsy Cloud's RPS-2862): its
   * tokens outlive a suspension in the IdP by 90 days at most.
   */
  public static final Duration MANAGED_EXPIRATION_DURATION = Duration.ofDays(90);

  private final PersonalAccessTokenRepository tokenRepository;
  private final UserRepository userRepository;
  private final PersonalAccessTokenMapper converter;
  private final Clock clock;

  private @Nullable AuditEventService auditEventService;

  @Autowired
  public PersonalAccessTokenService(
      final PersonalAccessTokenRepository tokenRepository,
      final UserRepository userRepository,
      final PersonalAccessTokenMapper converter) {
    this(tokenRepository, userRepository, converter, Clock.systemUTC());
  }

  /**
   * A service that reads {@code clock} instead of the system clock, so a test can put "now" on
   * either side of midnight UTC, where the last day of the expiration date changes.
   */
  PersonalAccessTokenService(
      final PersonalAccessTokenRepository tokenRepository,
      final UserRepository userRepository,
      final PersonalAccessTokenMapper converter,
      final Clock clock) {
    this.tokenRepository = tokenRepository;
    this.userRepository = userRepository;
    this.converter = converter;
    this.clock = clock;
  }

  /**
   * Setter-injected, so that the tests that build this service by hand need no audit log
   * (RPS-2846). Without it nothing is recorded.
   */
  @Autowired(required = false)
  public void setAuditEventService(final @Nullable AuditEventService auditEventService) {
    this.auditEventService = auditEventService;
  }

  private void audit(final String action, final String tokenName, final Map<String, ?> details) {

    final var audit = this.auditEventService;

    if (audit != null) {
      audit.record(action, AuditTarget.of(AuditTargetTypes.ACCESS_TOKEN, tokenName), details);
    }
  }

  /**
   * Records as {@code userId} itself: the connector token is created by the token exchange, which
   * the user's AI client calls without a session (RPS-2846), so there is no current actor.
   */
  private void auditAsUser(
      final UUID userId,
      final String action,
      final String tokenName,
      final Map<String, ?> details) {

    final var audit = this.auditEventService;

    if (audit != null) {
      final var username =
          this.userRepository.findById(userId).map(User::getUsername).orElse(userId.toString());

      audit.recordAs(
          AuditActor.user(userId, username),
          action,
          AuditTarget.of(AuditTargetTypes.ACCESS_TOKEN, tokenName),
          details);
    }
  }

  private static Map<String, Object> created(
      final PersonalAccessTokenKind kind, final Set<TokenScope> scopes, final Instant expiresAt) {

    return Map.of(
        AuditDetailKeys.TOKEN_KIND,
        kind.name(),
        AuditDetailKeys.SCOPES,
        scopes.stream().map(TokenScope::getValue).sorted().toList(),
        AuditDetailKeys.EXPIRES_AT,
        expiresAt.toString());
  }

  public Page<PersonalAccessTokenListItem> getTokens(final UUID userId, final Pageable pageable) {

    return this.tokenRepository.findAllByUserIdAndKind(
        userId, PersonalAccessTokenKind.PERSONAL, pageable);
  }

  /**
   * The connector tokens of {@code userId} that still work (RPS-2660): the connected applications
   * of the user. An expired one is left out.
   */
  public Page<PersonalAccessTokenListItem> getConnectorTokens(
      final UUID userId, final Pageable pageable) {

    return this.tokenRepository.findAllByUserIdAndKindAndExpirationDateAfter(
        userId, PersonalAccessTokenKind.CONNECTOR, this.now(), pageable);
  }

  /**
   * The token whose secret is {@code token}, expired or not: the caller decides what an expired one
   * means ({@link PersonalAccessTokenInfo#isExpired()}).
   */
  public Optional<PersonalAccessTokenInfo> findByToken(final String token) {

    return this.tokenRepository.findByTokenHash(TokenHash.hash(token)).map(this.converter::toInfo);
  }

  /**
   * The token with this id, expired or not, for a request that carries a JWT minted from it: the
   * row is read again on every request, so a revoked token stops working at once.
   */
  public Optional<PersonalAccessTokenInfo> findById(final UUID tokenId) {

    return this.tokenRepository.findById(tokenId).map(this.converter::toInfo);
  }

  /**
   * What a token says about itself, for the route a client calls with a token to learn what it is.
   *
   * @throws ItemNotFoundException if there is no such token
   */
  public AccessTokenInfo getWhoAmI(final UUID tokenId) {

    final var token =
        this.tokenRepository
            .findById(tokenId)
            .orElseThrow(() -> new ItemNotFoundException(ErrorConstants.ACCESS_TOKEN_NOT_FOUND));

    final var whoAmI = this.converter.toWhoAmI(this.converter.toInfo(token));

    // Only a CLI login carries the consent (RPS-2757); a personal token has none, and rp keeps its
    // scopes as the only limit.
    if (token.getKind() != PersonalAccessTokenKind.PERSONAL) {
      whoAmI.setHighImpact(token.isHighImpact());
    }

    return whoAmI;
  }

  /**
   * Creates a personal token for {@code userId} that the caller may hold in full: the form may ask
   * for any scope. The answer carries the secret, which is returned once and never stored: only its
   * hash is.
   *
   * @throws BadRequestException if no scope is asked for, the date is in the past or too far ahead,
   *     or the user already holds {@link #MAX_TOKENS_PER_USER} tokens
   */
  @Transactional
  public AccessTokenCreated createToken(final UUID userId, final AccessTokenForm form) {

    return this.mintToken(userId, form, EnumSet.allOf(TokenScope.class));
  }

  /**
   * Creates a personal token for {@code userId} with at most the scopes in {@code grantable}: what
   * the credential of the caller may hand on. A login may hand on every scope; a token only its own
   * and the ones below them on the ladder ({@link TokenScope#covers}, RPS-2443), so a {@code
   * repo:manage} token can mint a {@code repo:read} one, and minting can never widen what the
   * caller can do.
   *
   * @throws BadRequestException ({@code validationError}) if the form asks for a scope that {@code
   *     grantable} does not cover
   * @throws BadRequestException as {@link #createToken(UUID, AccessTokenForm)}
   */
  @Transactional
  public AccessTokenCreated createToken(
      final UUID userId, final AccessTokenForm form, final Set<TokenScope> grantable) {

    return this.mintToken(userId, form, grantable);
  }

  private AccessTokenCreated mintToken(
      final UUID userId, final AccessTokenForm form, final Set<TokenScope> grantable) {

    final var now = this.now();
    final var scopes = requestedScopes(form);
    final var expirationDate =
        resolveExpirationDate(form.getExpirationDate(), now, () -> this.maxExpirationOf(userId));

    if (!TokenScope.covers(grantable, scopes)) {
      throw new BadRequestException(ProtocolErrorCodes.VALIDATION_ERROR);
    }

    this.lockUser(userId);
    this.requireRoom(userId, now);
    this.requireFreeName(userId, form.getName(), now);

    final var created =
        this.insert(
            userId,
            PersonalAccessTokenKind.PERSONAL,
            TokenFactory.personalAccessToken(),
            form.getName(),
            scopes,
            expirationDate);

    this.audit(
        AuditActions.ACCESS_TOKEN_CREATE,
        form.getName(),
        created(PersonalAccessTokenKind.PERSONAL, scopes, expirationDate));

    return created;
  }

  /**
   * Creates the temporary token of a CLI login (RPS-2039): {@link #TEMPORARY_TOKEN_LIFETIME} from
   * now, with {@code scopes} (what the user's own rights allow is applied on every request, so a
   * scope beyond them grants nothing). It does not count against {@link #MAX_TOKENS_PER_USER}, is
   * not listed, and does not revoke the previous one: that is {@link
   * #revokePreviousTemporaryTokens} once the new secret has been delivered, so a failed delivery
   * never leaves the user with none.
   *
   * <p>{@code highImpact} is the high-impact consent of the authorize screen (RPS-2757), which is
   * kept only together with {@code repo:manage}: {@code rp mcp} offers its high-impact tools to a
   * login that carries it.
   *
   * @throws BadRequestException if no scope is asked for
   */
  @Transactional
  public AccessTokenCreated createTemporaryToken(
      final UUID userId, final Set<TokenScope> scopes, final boolean highImpact) {

    if (scopes.isEmpty() || scopes.stream().anyMatch(Objects::isNull)) {
      throw new BadRequestException(ProtocolErrorCodes.VALIDATION_ERROR);
    }

    final var now = this.now();

    this.lockUser(userId);

    final var created =
        this.insert(
            userId,
            PersonalAccessTokenKind.TEMPORARY,
            TokenFactory.cliToken(),
            TEMPORARY_TOKEN_NAME,
            scopes,
            now.plus(TEMPORARY_TOKEN_LIFETIME));

    if (highImpact && scopes.contains(TokenScope.REPO_MANAGE)) {
      this.tokenRepository.findById(created.getId()).ifPresent(token -> token.setHighImpact(true));
    }

    this.audit(
        AuditActions.ACCESS_TOKEN_CREATE,
        TEMPORARY_TOKEN_NAME,
        created(PersonalAccessTokenKind.TEMPORARY, scopes, now.plus(TEMPORARY_TOKEN_LIFETIME)));

    return created;
  }

  /**
   * Revokes the temporary tokens of {@code userId} that are older than the temporary token {@code
   * tokenId}, which is the one the CLI now holds. A newer token is never revoked, so a login in
   * another tab that finished earlier cannot undo this one. Repeating it changes nothing.
   *
   * @throws ItemNotFoundException if the user holds no such temporary token
   */
  @Transactional
  public void revokePreviousTemporaryTokens(final UUID userId, final UUID tokenId) {

    final var current =
        this.tokenRepository
            .findByUserIdAndIdAndKind(userId, tokenId, PersonalAccessTokenKind.TEMPORARY)
            .orElseThrow(() -> new ItemNotFoundException(ErrorConstants.ACCESS_TOKEN_NOT_FOUND));

    this.tokenRepository.deleteByUserIdAndKindCreatedBefore(
        userId, PersonalAccessTokenKind.TEMPORARY, current.getCreatedAt());

    this.audit(
        AuditActions.ACCESS_TOKEN_REVOKE,
        TEMPORARY_TOKEN_NAME,
        Map.of(
            AuditDetailKeys.TOKEN_KIND,
            PersonalAccessTokenKind.TEMPORARY.name(),
            AuditDetailKeys.REASON,
            "previousCliLogins"));
  }

  /**
   * Creates the connector token of a consent (RPS-2660): {@link #CONNECTOR_TOKEN_IDLE_LIFETIME}
   * from now, named after the application, with {@code scopes}. It does not count against {@link
   * #MAX_TOKENS_PER_USER}; it has a cap of its own, {@link #MAX_CONNECTOR_TOKENS_PER_USER}, checked
   * under the same lock on the user. The expired connector tokens of the user are deleted first.
   *
   * <p>A refusal does not roll back the caller's transaction: the exchange that calls this has
   * already used up its one-time code, and that must hold whatever the answer.
   *
   * @throws BadRequestException ({@code connectorTokenLimitReached}) if the user already holds
   *     {@link #MAX_CONNECTOR_TOKENS_PER_USER} live connector tokens
   */
  @Transactional(noRollbackFor = BadRequestException.class)
  public AccessTokenCreated createConnectorToken(
      final UUID userId, final String name, final Set<TokenScope> scopes) {

    final var now = this.now();

    this.lockUser(userId);
    this.tokenRepository.deleteExpiredByUserIdAndKind(
        userId, PersonalAccessTokenKind.CONNECTOR, now);

    if (this.tokenRepository.countByUserIdAndKindAndExpirationDateAfter(
            userId, PersonalAccessTokenKind.CONNECTOR, now)
        >= MAX_CONNECTOR_TOKENS_PER_USER) {
      throw new BadRequestException(ErrorConstants.CONNECTOR_TOKEN_LIMIT_REACHED);
    }

    final var created =
        this.insert(
            userId,
            PersonalAccessTokenKind.CONNECTOR,
            TokenFactory.connectorToken(),
            name,
            scopes,
            now.plus(CONNECTOR_TOKEN_IDLE_LIFETIME));

    this.auditAsUser(
        userId,
        AuditActions.CONNECTOR_AUTHORIZE,
        name,
        created(
            PersonalAccessTokenKind.CONNECTOR, scopes, now.plus(CONNECTOR_TOKEN_IDLE_LIFETIME)));

    return created;
  }

  /**
   * Revokes a connector token of {@code userId} from the panel (RPS-2660). A token of another user,
   * and one of another kind, answer the same as one that does not exist.
   *
   * @throws ItemNotFoundException if the user holds no such connector token
   */
  @Transactional
  public void revokeConnectorToken(final UUID userId, final UUID tokenId) {

    final var token =
        this.tokenRepository
            .findByUserIdAndIdAndKind(userId, tokenId, PersonalAccessTokenKind.CONNECTOR)
            .orElseThrow(() -> new ItemNotFoundException(ErrorConstants.ACCESS_TOKEN_NOT_FOUND));

    this.tokenRepository.delete(token);

    this.audit(AuditActions.CONNECTOR_REVOKE, token.getName(), Map.of());
  }

  /**
   * Revokes the connector token a request is authenticated with (RPS-2660): the application ends
   * its own grant. Repeating it is harmless, but the second call no longer authenticates.
   */
  @Transactional
  public void revokeOwnConnectorToken(final PersonalAccessTokenInfo token) {

    if (!token.isConnector()) {
      throw new BadRequestException(ErrorConstants.NOT_A_CONNECTOR_TOKEN);
    }

    this.tokenRepository.deleteById(token.id());

    this.audit(AuditActions.CONNECTOR_REVOKE, token.name(), Map.of());
  }

  private AccessTokenCreated insert(
      final UUID userId,
      final PersonalAccessTokenKind kind,
      final String secret,
      final String name,
      final Set<TokenScope> scopes,
      final Instant expirationDate) {

    final var token = new PersonalAccessToken();

    token.setUser(this.userRepository.getReferenceById(userId));
    token.setKind(kind);
    token.setName(name);
    token.setTokenHash(TokenHash.hash(secret));
    token.setScopes(TokenScope.withImplicit(scopes));
    token.setExpirationDate(expirationDate);

    // Flushed here, not at commit: the creation time is generated by the INSERT, and the answer
    // reports it.
    this.tokenRepository.saveAndFlush(token);

    return this.converter.toCreated(this.converter.toInfo(token), secret);
  }

  /**
   * Revokes a personal token of {@code userId}. A token of another user, and a temporary token (it
   * is not managed from the panel), answer the same as one that does not exist, so nobody learns
   * which ids are taken.
   *
   * <p>The caller must be able to hand on every scope of the token ({@code grantable}), as {@link
   * #createToken} and {@link #rotateToken} require: a credential that cannot mint a token cannot
   * end one either, so a {@code repo:read} token cannot revoke a {@code repo:manage} one.
   *
   * @throws ItemNotFoundException if the user holds no such token
   * @throws AccessNotAllowedException if {@code grantable} does not cover the scopes of the token
   */
  @Transactional
  public void revokeToken(final UUID userId, final UUID tokenId, final Set<TokenScope> grantable) {

    final var token =
        this.tokenRepository
            .findByUserIdAndIdAndKind(userId, tokenId, PersonalAccessTokenKind.PERSONAL)
            .orElseThrow(() -> new ItemNotFoundException(ErrorConstants.ACCESS_TOKEN_NOT_FOUND));

    if (!TokenScope.covers(grantable, token.getScopes())) {
      throw new AccessNotAllowedException(ProtocolErrorCodes.ACCESS_DENIED);
    }

    this.tokenRepository.delete(token);

    this.audit(
        AuditActions.ACCESS_TOKEN_REVOKE,
        token.getName(),
        Map.of(AuditDetailKeys.TOKEN_KIND, PersonalAccessTokenKind.PERSONAL.name()));
  }

  /**
   * Replaces the secret of a personal token of {@code userId} (RPS-2429): the old secret stops
   * working with this transaction and the answer carries the new one, once. The token keeps its
   * name and its scopes and gets a <em>new id</em>, which is what makes the old secret end
   * everywhere: a JWT that a protocol client got in exchange for the old secret is read against the
   * id of its token on every request, so it would outlive an update in place until its own timeout.
   * The expiration date is the old one, unless the token has already expired: then it is 365 days
   * from now, as a new token without a date would be.
   *
   * <p>The caller must be able to hand on every scope of the token ({@code grantable}), or the
   * answer would give a narrow credential the secret of a broad one, which {@link #createToken}
   * refuses. A temporary token is not rotatable, and one of another user is not found, like in
   * {@link #revokeToken}.
   *
   * <p>The count against {@link #MAX_TOKENS_PER_USER} does not change, so a user at the limit can
   * rotate: the old row is deleted and the new one inserted in this transaction, under the same
   * lock on the user as {@link #createToken}. The one exception is an expired token, which was not
   * counted and is live again afterwards; it needs room like a new token.
   *
   * @throws ItemNotFoundException if the user holds no such token
   * @throws AccessNotAllowedException if {@code grantable} does not cover the scopes of the token
   * @throws BadRequestException if the token has expired and the user already holds {@link
   *     #MAX_TOKENS_PER_USER} tokens that have not
   */
  @Transactional
  public AccessTokenCreated rotateToken(
      final UUID userId, final UUID tokenId, final Set<TokenScope> grantable) {

    final var now = this.now();

    this.lockUser(userId);

    final var token =
        this.tokenRepository
            .findByUserIdAndIdAndKind(userId, tokenId, PersonalAccessTokenKind.PERSONAL)
            .orElseThrow(() -> new ItemNotFoundException(ErrorConstants.ACCESS_TOKEN_NOT_FOUND));

    if (!TokenScope.covers(grantable, token.getScopes())) {
      throw new AccessNotAllowedException(ProtocolErrorCodes.ACCESS_DENIED);
    }

    final var expired = !token.getExpirationDate().isAfter(now);

    if (expired) {
      this.requireRoom(userId, now);
      // An expired token is live again afterwards, so its name must be free like a new one's.
      this.requireFreeName(userId, token.getName(), now);
    }

    final var maximum = this.maxExpirationOf(userId);
    final var limit = now.plus(maximum);
    final var kept = token.getExpirationDate().isAfter(limit) ? limit : token.getExpirationDate();
    final var expirationDate = expired ? now.plus(maximum) : kept;

    this.tokenRepository.delete(token);

    final var rotated =
        this.insert(
            userId,
            PersonalAccessTokenKind.PERSONAL,
            TokenFactory.personalAccessToken(),
            token.getName(),
            token.getScopes(),
            expirationDate);

    this.audit(
        AuditActions.ACCESS_TOKEN_ROTATE,
        token.getName(),
        Map.of(AuditDetailKeys.EXPIRES_AT, expirationDate.toString()));

    return rotated;
  }

  /**
   * Refuses a name that a live personal token of the user already has, ignoring case (RPS-2655):
   * the name is how a person tells the tokens apart in the panel, in {@code rp auth status} and in
   * the logs. A revoked token is gone and an expired one is not live, so their names are free. It
   * runs under the lock on the user, like {@link #requireRoom}, so two requests cannot both take a
   * name. Names that were taken twice before this rule stay as they are.
   *
   * @throws ItemAlreadyExistException ({@code accessTokenNameInUse}, 409) if the name is taken
   */
  private void requireFreeName(final UUID userId, final String name, final Instant now) {

    if (this.tokenRepository.existsByUserIdAndKindAndNameIgnoreCaseAndExpirationDateAfter(
        userId, PersonalAccessTokenKind.PERSONAL, name, now)) {
      throw new ItemAlreadyExistException(ErrorConstants.ACCESS_TOKEN_NAME_IN_USE);
    }
  }

  /**
   * Records that {@code token} authenticated a request: its last use, and for a connector token
   * (RPS-2660) a new expiration date, {@link #CONNECTOR_TOKEN_IDLE_LIFETIME} from now but never
   * beyond {@link #CONNECTOR_TOKEN_MAX_LIFETIME} from its creation. The date is written only when
   * it moves by more than {@link #CONNECTOR_TOKEN_RENEWAL_STEP}, so a token in steady use costs at
   * most one such write a day.
   */
  @Transactional
  public void recordUse(final PersonalAccessTokenInfo token) {

    final var now = this.now();

    if (token.isConnector()) {
      final var renewed = connectorExpirationDate(token.createdAt(), now);

      if (renewed.isAfter(token.expirationDate().plus(CONNECTOR_TOKEN_RENEWAL_STEP))) {
        this.tokenRepository.updateLastUsedTimeAndExpirationDate(token.id(), now, renewed);
        return;
      }
    }

    this.tokenRepository.updateLastUsedTime(token.id(), now);
  }

  /**
   * The expiration date of a connector token created at {@code createdAt} and used at {@code now}:
   * {@link #CONNECTOR_TOKEN_IDLE_LIFETIME} ahead, capped at {@link #CONNECTOR_TOKEN_MAX_LIFETIME}
   * from its creation.
   */
  static Instant connectorExpirationDate(final Instant createdAt, final Instant now) {

    final var idle = now.plus(CONNECTOR_TOKEN_IDLE_LIFETIME);
    final var cap = createdAt.plus(CONNECTOR_TOKEN_MAX_LIFETIME);

    return idle.isBefore(cap) ? idle : cap;
  }

  /**
   * The moment of the request, truncated to microseconds, which is what the column keeps. The
   * database rounds a finer value, and that would make the answer differ from the stored date in
   * its last digits, and round the very last instant of a day into the next day.
   */
  private Instant now() {

    return this.clock.instant().truncatedTo(ChronoUnit.MICROS);
  }

  private static Set<TokenScope> requestedScopes(final AccessTokenForm form) {

    final var scopes = form.getScopes();

    if (scopes == null || scopes.isEmpty() || scopes.stream().anyMatch(Objects::isNull)) {
      throw new BadRequestException(ProtocolErrorCodes.VALIDATION_ERROR);
    }

    return scopes;
  }

  /**
   * Deletes every token of {@code userId}, of every kind: personal, temporary (the CLI's) and
   * connector (RPS-2933, a suspension). Recorded by the caller, with the count.
   *
   * @return how many were deleted
   */
  @Transactional
  public int revokeAll(final UUID userId) {
    return this.tokenRepository.deleteAllByUserId(userId);
  }

  /**
   * The longest a personal token of {@code userId} may last: {@link #MANAGED_EXPIRATION_DURATION}
   * for a user the SSO connection manages (RPS-2933), else {@link #DEFAULT_EXPIRATION_DURATION}.
   */
  private Duration maxExpirationOf(final UUID userId) {

    final var managed = this.userRepository.findById(userId).filter(UserSsoUtils::isManaged);

    return managed.isPresent() ? MANAGED_EXPIRATION_DURATION : DEFAULT_EXPIRATION_DURATION;
  }

  /**
   * The date a token expires on: the one asked for (truncated to microseconds) if it is in the
   * future and not beyond the last day the panel offers, and the user's maximum from {@code now} if
   * none was asked for. The maximum ({@link #maxExpirationOf}) is read only when it can matter.
   */
  private static Instant resolveExpirationDate(
      final @Nullable Instant requested, final Instant now, final Supplier<Duration> maximum) {

    if (requested == null) {
      return now.plus(maximum.get());
    }

    // Truncated before it is checked, so that what is checked is what is stored: a date a
    // nanosecond after now is now once truncated, and a date in the last nanosecond of the last
    // day stays on that day instead of being rounded into the next one by the database.
    final var date = requested.truncatedTo(ChronoUnit.MICROS);

    if (!date.isAfter(now)) {
      throw new BadRequestException(ErrorConstants.ACCESS_TOKEN_EXPIRATION_IN_PAST);
    }

    if (isBeyondMaximumExpiration(date, now, DEFAULT_EXPIRATION_DURATION)
        || (isBeyondMaximumExpiration(date, now, MANAGED_EXPIRATION_DURATION)
            && isBeyondMaximumExpiration(date, now, maximum.get()))) {
      throw new BadRequestException(ErrorConstants.ACCESS_TOKEN_EXPIRATION_TOO_LATE);
    }

    return date;
  }

  /**
   * Whether the date falls after the last day a token can last, which is today plus {@code maximum}
   * in UTC. The days are compared, not the instants: a client sends the chosen day at the current
   * time of day, so an instant comparison would reject its own maximum by a few milliseconds.
   */
  private static boolean isBeyondMaximumExpiration(
      final Instant expirationDate, final Instant now, final Duration maximum) {

    final var lastDay = now.plus(maximum).atZone(ZoneOffset.UTC).toLocalDate();

    return expirationDate.atZone(ZoneOffset.UTC).toLocalDate().isAfter(lastDay);
  }

  /**
   * Locks the user row exclusively until the transaction ends. Two creates of one user are
   * serialized by it (the second waits, then counts the first one's token), and a deletion of the
   * user that races this request either waits for the insert, or has already committed and is
   * caught here, instead of a foreign-key violation surfacing from the insert.
   */
  private void lockUser(final UUID userId) {

    if (this.userRepository.lockUserIdForUpdate(userId).isEmpty()) {
      throw new UnAuthorizedException(ProtocolErrorCodes.UN_AUTHORIZED);
    }
  }

  private void requireRoom(final UUID userId, final Instant now) {

    if (this.tokenRepository.countByUserIdAndKindAndExpirationDateAfter(
            userId, PersonalAccessTokenKind.PERSONAL, now)
        >= MAX_TOKENS_PER_USER) {
      throw new BadRequestException(ErrorConstants.ACCESS_TOKEN_LIMIT_REACHED);
    }
  }
}
