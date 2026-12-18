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
package io.repsy.os.shared.auth;

import io.repsy.core.error_handling.exceptions.AccessNotAllowedException;
import io.repsy.core.error_handling.exceptions.BadRequestException;
import io.repsy.core.error_handling.exceptions.UnAuthorizedException;
import io.repsy.os.shared.audit.dtos.AuditActor;
import io.repsy.os.shared.audit.utils.AuditCallerUtils;
import io.repsy.os.shared.auth.dtos.PanelSession;
import io.repsy.os.shared.auth.dtos.TokenManagerSession;
import io.repsy.os.shared.auth.utils.AuthUtils;
import io.repsy.os.shared.auth.utils.JwtUtils;
import io.repsy.os.shared.constants.ErrorConstants;
import io.repsy.os.shared.token.dtos.PersonalAccessTokenInfo;
import io.repsy.os.shared.token.dtos.TokenScope;
import io.repsy.os.shared.token.services.PersonalAccessTokenService;
import io.repsy.os.shared.user.contracts.AdminAuthenticator;
import io.repsy.os.shared.user.dtos.UserInfo;
import io.repsy.os.shared.user.entities.UserRole;
import io.repsy.os.shared.user.services.UserTxService;
import io.repsy.protocols.shared.constants.ProtocolErrorCodes;
import java.util.EnumSet;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

@Slf4j
@Component
@RequiredArgsConstructor
public final class PanelAuthHelper implements AdminAuthenticator {

  private final JwtUtils jwtUtils;
  private final UserTxService userTxService;

  private @Nullable PersonalAccessTokenService personalAccessTokens;

  /**
   * Setter-injected, so that a helper built by hand in a unit test needs no service. Without it no
   * personal access token is known.
   */
  @Autowired(required = false)
  public void setPersonalAccessTokens(
      final @Nullable PersonalAccessTokenService personalAccessTokens) {
    this.personalAccessTokens = personalAccessTokens;
  }

  /**
   * Authenticates a web UI API request with the access token of a login. A personal access token is
   * not accepted here: {@link #authenticate} and every method that builds on it take a login only.
   * The routes a command line client needs have an entry point of their own below.
   */
  public UserInfo authenticate(final String authHeader) {
    return this.authenticateSession(authHeader).user();
  }

  /**
   * Authenticates like {@link #authenticate} and also returns the session start of the token, for
   * endpoints that mint new tokens. The token is verified and decoded once.
   */
  public PanelSession authenticateSession(final String authHeader) {
    final var claims = this.jwtUtils.extractPanelClaims(authHeader);
    final var user = this.userTxService.getAuthenticatedUserByUsername(claims.username());

    // The token version and the user id (RPS-1604), as ProtocolAuthService#authenticatePanelBearer
    // does for the @RepoOperation routes.
    if (!claims.issuedTo(user)) {
      throw new UnAuthorizedException(ErrorConstants.SESSION_EXPIRED);
    }

    AuditCallerUtils.remember(AuditActor.user(user.getId(), user.getUsername()));

    return new PanelSession(user, claims.sessionStart());
  }

  /**
   * Authenticates the caller of a panel route that a command line client may call with a token
   * (RPS-2227): a login, or a personal access token that holds {@code scope} or a broader one
   * ({@link TokenScope#isCoveredBy}). A token without it is signed in but not allowed, so it is
   * answered {@code 403 accessDenied}; a token that is unknown or expired is a 401.
   */
  public UserInfo authenticateWithScope(final String authHeader, final TokenScope scope) {
    return this.authenticateOrPersonalAccessToken(authHeader, scope);
  }

  /**
   * Authenticates the caller of the repo-wide reads, the repo list and counts, the usage and the
   * scan browser: a login, or a personal access token that may read ({@code repo:read}).
   */
  public UserInfo authenticateRepoReader(final String authHeader) {
    return this.authenticateWithScope(authHeader, TokenScope.REPO_READ);
  }

  /**
   * Authenticates the caller of the repo creation: a login, or a personal access token with {@code
   * repo:manage}. The caller still has to be an ADMIN ({@link #requireAdmin}), which a scope cannot
   * give.
   */
  public UserInfo authenticateRepoCreator(final String authHeader) {
    return this.authenticateWithScope(authHeader, TokenScope.REPO_MANAGE);
  }

  /**
   * Authenticates the caller of {@code GET /api/profile/access-tokens/current}, the one route that
   * is for a personal access token: it answers what the token is. A login is a valid caller and is
   * answered {@code notAnAccessToken} (400), as it has no token to describe.
   */
  public PersonalAccessTokenInfo authenticateAccessToken(final String authHeader) {

    final var secret = AuthUtils.personalAccessTokenSecretOf(authHeader);

    if (secret == null) {
      this.authenticate(authHeader);

      throw new BadRequestException(ErrorConstants.NOT_AN_ACCESS_TOKEN);
    }

    final var token = this.liveToken(secret);

    this.touch(token);

    return token;
  }

  /**
   * Authenticates the caller of the personal access token routes ({@code POST}, {@code GET}, {@code
   * DELETE /api/profile/access-tokens} and {@code POST .../actions/rotate}): a login, a
   * <em>temporary</em> token (RPS-2039), or a long-lived personal token (RPS-2440). A personal
   * token used to be refused with 401 because a leaked token should not mint its replacement, but
   * it already holds the scopes to mint deploy tokens, so the refusal only stopped a CI from
   * rotating its own credentials.
   *
   * <p>What does not change is the limit on what a token can hand on: a login may hand on every
   * scope, any other token only its own ({@link TokenManagerSession#grantable()}), so a narrow
   * token cannot widen itself. A token that is unknown or expired is still refused with 401, and
   * the routes act on the user of the token only. {@link #authenticate} stays login-only, so no
   * personal or temporary token can reach the routes that mint a temporary token.
   *
   * <p>A call made with a token is logged with the kind and id of the token (never its secret), so
   * it can be told from one made with a login.
   */
  public TokenManagerSession authenticateTokenManager(final String authHeader) {

    final var secret = AuthUtils.personalAccessTokenSecretOf(authHeader);

    if (secret == null) {
      return new TokenManagerSession(
          this.authenticate(authHeader), EnumSet.allOf(TokenScope.class));
    }

    final var token = this.liveToken(secret);

    // A connected application holds a grant, not a credential it may hand on (RPS-2660): it can
    // neither mint, rotate nor revoke a token. It can end its own grant, which is a route of its
    // own (authenticateConnectorToken).
    if (token.isConnector()) {
      throw new AccessNotAllowedException(ProtocolErrorCodes.ACCESS_DENIED);
    }

    final var user = this.userTxService.getAuthenticatedUserById(token.userId());

    this.touch(token);

    log.info(
        "Token management with a {} token: tokenId={}, userId={}",
        token.kind(),
        token.id(),
        token.userId());

    return new TokenManagerSession(user, token.scopes());
  }

  /**
   * Authenticates the caller of {@code DELETE /api/profile/connector-tokens/current} (RPS-2660): a
   * live connector token ({@code rat-}), which is answered with itself. A login, and a personal or
   * temporary token, are valid callers with no connector token to end and are answered {@code
   * notAConnectorToken} (400); anything else is a 401.
   */
  public PersonalAccessTokenInfo authenticateConnectorToken(final String authHeader) {

    final var secret = AuthUtils.personalAccessTokenSecretOf(authHeader);

    if (secret == null) {
      this.authenticate(authHeader);

      throw new BadRequestException(ErrorConstants.NOT_A_CONNECTOR_TOKEN);
    }

    final var token = this.liveToken(secret);

    if (!token.isConnector()) {
      throw new BadRequestException(ErrorConstants.NOT_A_CONNECTOR_TOKEN);
    }

    return token;
  }

  private UserInfo authenticateOrPersonalAccessToken(
      final String authHeader, final TokenScope required) {

    final var secret = AuthUtils.personalAccessTokenSecretOf(authHeader);

    if (secret == null) {
      return this.authenticate(authHeader);
    }

    final var token = this.liveToken(secret);

    // Signed in but not allowed is a 403 on the panel API, not a 401 (RPS-1284).
    if (!required.isCoveredBy(token.scopes())) {
      throw new AccessNotAllowedException(ProtocolErrorCodes.ACCESS_DENIED);
    }

    final var user = this.userTxService.getAuthenticatedUserById(token.userId());

    this.touch(token);

    return user;
  }

  private PersonalAccessTokenInfo liveToken(final String secret) {

    final var service = this.personalAccessTokens;
    final var found = service == null ? null : service.findByToken(secret).orElse(null);

    if (found == null || found.isExpired()) {
      throw new UnAuthorizedException(ProtocolErrorCodes.UN_AUTHORIZED);
    }

    AuditCallerUtils.remember(
        AuditActor.accessToken(found.id(), found.username(), found.name(), found.isConnector()));

    return found;
  }

  private void touch(final PersonalAccessTokenInfo token) {

    final var service = this.personalAccessTokens;

    if (service != null) {
      service.recordUse(token);
    }
  }

  /**
   * Authenticates an ADMIN with a login, and refuses every personal access token with {@code 403
   * accessDenied} whatever its scopes (RPS-2930): a route that configures how the instance signs
   * people in is not one a token may reach. A token that is unknown or expired is still a 401.
   */
  public void authenticateAdminLogin(final String authHeader) {

    final var secret = AuthUtils.personalAccessTokenSecretOf(authHeader);

    if (secret != null) {
      this.liveToken(secret);

      throw new AccessNotAllowedException(ProtocolErrorCodes.ACCESS_DENIED);
    }

    this.authenticateAdmin(authHeader);
  }

  @Override
  public void authenticateAdmin(final String authHeader) {
    this.requireAdmin(this.authenticate(authHeader));
  }

  public void requireAdmin(final UserInfo userInfo) {
    if (userInfo.getRole() != UserRole.ADMIN) {
      throw new AccessNotAllowedException(ProtocolErrorCodes.ACCESS_DENIED);
    }
  }
}
