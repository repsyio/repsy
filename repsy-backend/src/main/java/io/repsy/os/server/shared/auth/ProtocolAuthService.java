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
package io.repsy.os.server.shared.auth;

import static io.repsy.os.shared.auth.utils.AuthUtils.AUTH_BEARER;
import static io.repsy.os.shared.auth.utils.AuthUtils.extractCredentialsFromAuthHeader;
import static io.repsy.os.shared.auth.utils.AuthUtils.extractCredentialsFromBasicToken;
import static io.repsy.os.shared.auth.utils.AuthUtils.isBasicToken;
import static io.repsy.os.shared.auth.utils.AuthUtils.isBearerToken;
import static io.repsy.os.shared.auth.utils.AuthUtils.removeBasicPrefix;

import io.repsy.core.error_handling.exceptions.AccessNotAllowedException;
import io.repsy.core.error_handling.exceptions.BadRequestException;
import io.repsy.core.error_handling.exceptions.UnAuthorizedException;
import io.repsy.os.generated.model.RepoPermissionInfo;
import io.repsy.os.server.shared.token.dtos.DeployTokenInfo;
import io.repsy.os.server.shared.token.services.DeployTokenService;
import io.repsy.os.shared.audit.dtos.AuditActor;
import io.repsy.os.shared.audit.utils.AuditCallerUtils;
import io.repsy.os.shared.auth.dtos.AuthenticationType;
import io.repsy.os.shared.auth.dtos.PermissionInfo;
import io.repsy.os.shared.auth.services.RevokedProtocolTokenService;
import io.repsy.os.shared.auth.utils.AuthUtils;
import io.repsy.os.shared.auth.utils.JwtUtils;
import io.repsy.os.shared.auth.utils.TokenRealm;
import io.repsy.os.shared.constants.ErrorConstants;
import io.repsy.os.shared.repo.dtos.RepoInfo;
import io.repsy.os.shared.team.services.TeamGrantService;
import io.repsy.os.shared.token.dtos.PersonalAccessTokenInfo;
import io.repsy.os.shared.token.dtos.TokenScope;
import io.repsy.os.shared.token.dtos.TokenType;
import io.repsy.os.shared.token.services.PersonalAccessTokenService;
import io.repsy.os.shared.token.utils.DeployTokenFingerprintUtils;
import io.repsy.os.shared.user.dtos.UserInfo;
import io.repsy.os.shared.user.entities.UserRole;
import io.repsy.os.shared.user.services.UserTxService;
import io.repsy.protocols.shared.auth.AuthFailureThrottle;
import io.repsy.protocols.shared.auth.PasswordHasher;
import io.repsy.protocols.shared.auth.VerifiedPasswordCache;
import io.repsy.protocols.shared.constants.ProtocolErrorCodes;
import io.repsy.protocols.shared.repo.dtos.Credentials;
import io.repsy.protocols.shared.repo.dtos.Permission;
import jakarta.servlet.http.HttpServletRequest;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class ProtocolAuthService {

  protected final UserTxService userTxService;
  protected final JwtUtils jwtUtils;
  protected final DeployTokenService deployTokenService;
  protected final VerifiedPasswordCache verifiedPasswordCache;
  protected final AuthFailureThrottle authFailureThrottle;

  private @Nullable RevokedProtocolTokenService revokedTokens;
  private @Nullable PersonalAccessTokenService personalAccessTokens;
  private @Nullable TeamGrantService teamGrants;

  /**
   * Setter-injected so that the protocol auth components, which all pass the five arguments above
   * to {@code super}, need no change. It is always present in the application; it is absent only in
   * a unit test that builds a component by hand, which then has no revoked tokens.
   */
  @Autowired(required = false)
  public void setRevokedTokens(final @Nullable RevokedProtocolTokenService revokedTokens) {
    this.revokedTokens = revokedTokens;
  }

  /**
   * Setter-injected for the same reason as {@link #setRevokedTokens}. Without it (a unit test that
   * builds a component by hand) no personal access token is known, so every {@code rut-} and {@code
   * rct-} secret is refused.
   */
  @Autowired(required = false)
  public void setPersonalAccessTokens(
      final @Nullable PersonalAccessTokenService personalAccessTokens) {
    this.personalAccessTokens = personalAccessTokens;
  }

  /**
   * Setter-injected for the same reason as {@link #setRevokedTokens}. Without it (a unit test that
   * builds a component by hand) no team grant is known, so only an ADMIN manages (RPS-2877).
   */
  @Autowired(required = false)
  public void setTeamGrants(final @Nullable TeamGrantService teamGrants) {
    this.teamGrants = teamGrants;
  }

  /**
   * The credential a protocol request carries, which is its {@code Authorization} header and
   * nothing else. A {@code ?token=} query parameter is not read: a credential in a URL ends up in
   * browser history, proxy and access logs and {@code Referer} headers (RPS-1044). No supported
   * package manager sends one; a browser navigation that cannot set the header uses the single-path
   * download token instead (RPS-980).
   */
  public @Nullable String emulateAuthHeader(final HttpServletRequest request) {

    return request.getHeader(HttpHeaders.AUTHORIZATION);
  }

  /**
   * Authorizes a bearer JWT or deploy token. Protocol endpoints take protocol tokens only.
   *
   * <p>A JWT minted from a deploy token ({@link AuthenticationType#DEPLOY_TOKEN}) is authorized as
   * that deploy token: bound to its repo, read-only and expiry checked. Its {@code username} claim
   * is whatever the client typed into the Basic credentials, so it never identifies a user
   * (RPS-979).
   *
   * <p>A Bearer value that starts with {@code rut-} or {@code rct-} is a personal access token and
   * nothing else: it is authorized as one or refused, and never reaches the JWT or the password
   * checks (see {@link #tryAuthorizeWithPat}). A JWT minted from one ({@link
   * AuthenticationType#PERSONAL_ACCESS_TOKEN}) is authorized as that token, read again.
   *
   * <p>A Bearer value that is neither a live deploy token nor a verifiable protocol JWT answers
   * {@code unAuthorized} and counts against {@link AuthFailureThrottle}, like a wrong Basic
   * password (RPS-1209). An expired protocol JWT is answered {@code sessionExpired} and not
   * counted.
   */
  public void handleBearerAuth(
      final String authHeader, final UUID repoId, final Permission permission) {

    final var bearerToken = authHeader.substring(AUTH_BEARER.length());

    if (this.tryAuthorizeWithPatBearer(bearerToken, permission, repoId)) {
      return;
    }

    if (this.acceptsRawDeployTokenBearer()
        && this.tryAuthorizeWithDeployToken(repoId, bearerToken, permission)) {
      return;
    }

    final var authenticationType = this.verifiedAuthenticationType(authHeader);

    this.rejectRevokedToken(bearerToken);

    this.authorizeByAuthenticationType(authenticationType, authHeader, repoId, permission);
  }

  private void authorizeByAuthenticationType(
      final AuthenticationType authenticationType,
      final String authHeader,
      final UUID repoId,
      final Permission permission) {

    switch (authenticationType) {
      case DEPLOY_TOKEN ->
          this.authorizeTokenRequestTokenId(
              repoId,
              this.jwtUtils.extractUserId(authHeader, TokenRealm.PROTOCOL),
              this.jwtUtils.extractDeployTokenFingerprint(authHeader, TokenRealm.PROTOCOL),
              permission);

      // The JWT of a personal access token exchange (Docker): the token row is read again.
      case PERSONAL_ACCESS_TOKEN ->
          this.authorizePersonalAccessTokenJwt(authHeader, permission, repoId);

      // A scanner token is repo-scoped and has no user; only Docker knows how to authorize one, so
      // every other protocol keeps refusing it through the hook's default.
      case DOCKER_SCAN -> this.authorizeScannerBearer(authHeader, repoId, permission);

      // An anonymous token has no user either, so its username claim must not be looked up
      // (RPS-986).
      case ANONYMOUS -> throw new UnAuthorizedException(ProtocolErrorCodes.UN_AUTHORIZED);

      case null, default -> this.authorizeJWTRequest(authHeader, permission, repoId);
    }
  }

  /**
   * Refuses a protocol JWT that was revoked, for example by {@code npm logout} (RPS-1361). It is
   * called after the signature was verified, so a made-up Bearer value never costs a lookup. A
   * revoked token is a credential Repsy recognizes, so like a revoked deploy token it is refused
   * with {@code unAuthorized} and does not count against {@link AuthFailureThrottle}.
   *
   * @param token The JWT without its {@code Bearer} prefix
   */
  protected void rejectRevokedToken(final String token) {
    final var registry = this.revokedTokens;

    if (registry != null && registry.isRevoked(token)) {
      throw new UnAuthorizedException(ProtocolErrorCodes.UN_AUTHORIZED);
    }
  }

  /**
   * Whether a raw deploy-token secret may be presented as the Bearer value itself, as {@link
   * #tryAuthorizeWithDeployToken} checks. True for every protocol except Docker, whose clients
   * exchange Basic credentials for a JWT at {@code /v2/token} first: a raw deploy-token secret
   * handed to {@code /v2} as a Bearer value must be refused, not silently accepted.
   */
  protected boolean acceptsRawDeployTokenBearer() {
    return true;
  }

  /**
   * Authorizes a {@link AuthenticationType#DOCKER_SCAN} bearer token. Only Docker issues this type
   * (a repo-scoped, user-less token minted for its vulnerability scanner), so every other protocol
   * keeps this default of refusing it.
   */
  protected void authorizeScannerBearer(
      final String authHeader, final UUID repoId, final Permission permission) {
    throw new UnAuthorizedException(ProtocolErrorCodes.UN_AUTHORIZED);
  }

  /**
   * Verifies the bearer JWT and returns its authentication type. A Bearer value that is no live
   * deploy token and no protocol JWT is a wrong credential: it answers {@code unAuthorized} like a
   * wrong password and counts as one failure against the client (RPS-1209), whether the JWT has a
   * bad signature, the wrong realm or is no JWT at all.
   *
   * <p>A validly signed JWT that has merely expired is a credential Repsy recognizes, not a guess:
   * Docker and Helm clients hold short-lived tokens, and a long push over a shared address, with
   * its parallel layer uploads, would otherwise spend the budget of every client behind it. It is
   * answered {@code sessionExpired} as before and is not counted.
   *
   * <p>{@link JwtUtils#extractAuthenticationType} rejects a claim it does not recognize with {@link
   * BadRequestException}. That is right for a request body the client controls, but an unrecognized
   * {@code authentication_type} claim in a bearer token is a credential problem, not a bad request,
   * so every protocol answers it the same way an invalid signature would: 401 (RPS-1171).
   *
   * <p>The check comes after the verification, so a verified token is never refused for the count,
   * like a remembered password (RPS-1092). What Repsy recognized but refuses (a revoked or
   * read-only deploy token, no ADMIN for MANAGE) is decided later and does not count either.
   */
  private AuthenticationType verifiedAuthenticationType(final String authHeader) {
    try {
      return this.jwtUtils.extractAuthenticationType(authHeader, TokenRealm.PROTOCOL);
    } catch (final UnAuthorizedException ex) {
      if (ErrorConstants.SESSION_EXPIRED.equals(ex.getMessage())) {
        throw ex;
      }
      throw this.countedUnAuthorized();
    } catch (final BadRequestException _) {
      throw this.countedUnAuthorized();
    }
  }

  /** Counts one failed credential against the client and returns the answer to give for it. */
  private UnAuthorizedException countedUnAuthorized() {
    this.authFailureThrottle.checkAllowed();
    this.authFailureThrottle.recordFailure();
    return new UnAuthorizedException(ProtocolErrorCodes.UN_AUTHORIZED);
  }

  /**
   * Authorizes a read with a download token, which the web UI hands to a browser navigation because
   * that cannot set an {@code Authorization} header. The token opens one path of one repo, for
   * reads only; the caller was authorized when it asked for the token.
   */
  public void handleDownloadToken(
      final String token, final UUID repoId, final String path, final Permission permission) {

    if (permission != Permission.READ) {
      throw new UnAuthorizedException(ProtocolErrorCodes.UN_AUTHORIZED);
    }

    this.jwtUtils.verifyDownloadToken(token, repoId, path);
  }

  public void handleBasicAuth(
      final String authHeader, final Permission permission, final UUID repoId) {

    final var basicToken = removeBasicPrefix(authHeader);
    final var credentials = extractCredentialsFromBasicToken(basicToken);

    if (credentials == null) {
      throw new UnAuthorizedException(ProtocolErrorCodes.UN_AUTHORIZED);
    }

    if (this.tryAuthorizeWithPat(credentials.getPassword(), permission, repoId)) {
      return;
    }

    if (this.tryAuthorizeWithDeployToken(repoId, credentials.getPassword(), permission)) {
      return;
    }

    this.handleUsernamePasswordAuthentication(credentials, permission, repoId);
  }

  /**
   * Authorizes an already authenticated user on a protocol (wire) route. A user without the needed
   * permission is answered {@code unAuthorized} (401), which is the answer package managers expect
   * and act on. The web UI API uses {@link #authorizePanelUser} instead.
   */
  public PermissionInfo authorizeUser(
      final @Nullable UserInfo userInfo, final Permission permission) {

    return this.authorizeUser(userInfo, permission, null);
  }

  /**
   * Like {@link #authorizeUser(UserInfo, Permission)} on one repo: a user who is no ADMIN manages
   * it when one of their teams does (RPS-2877). The effective permission is the highest of the
   * user's own (every user reads and writes, an ADMIN manages) and their teams' grants.
   */
  public PermissionInfo authorizeUser(
      final @Nullable UserInfo userInfo, final Permission permission, final @Nullable UUID repoId) {

    if (userInfo == null) {
      throw new UnAuthorizedException(ProtocolErrorCodes.UN_AUTHORIZED);
    }

    final var canManage = this.canManage(userInfo, repoId);

    checkPermission(permission, canManage);

    return PermissionInfo.builder().canRead(true).canWrite(true).canManage(canManage).build();
  }

  /**
   * Authorizes an already authenticated user on a web UI API route ({@code @RepoOperation}). It
   * differs from {@link #authorizeUser} in one thing: a signed-in user who lacks the role for the
   * operation ({@code MANAGE} needs ADMIN) is answered {@code accessDenied} (403, as {@code
   * PanelAuthHelper#requireAdmin} does), not {@code unAuthorized} (401). Only a missing or invalid
   * credential is a 401 there, so the SPA can tell a lost session from a refused action (RPS-1284).
   * A {@code null} user is still a 401.
   */
  public PermissionInfo authorizePanelUser(
      final @Nullable UserInfo userInfo, final Permission permission) {

    return this.authorizePanelUser(userInfo, permission, null);
  }

  /** Like {@link #authorizePanelUser(UserInfo, Permission)} on one repo, with its team grants. */
  public PermissionInfo authorizePanelUser(
      final @Nullable UserInfo userInfo, final Permission permission, final @Nullable UUID repoId) {

    if (userInfo != null && permission == Permission.MANAGE && !this.canManage(userInfo, repoId)) {
      throw new AccessNotAllowedException(ProtocolErrorCodes.ACCESS_DENIED);
    }

    return this.authorizeUser(userInfo, permission, repoId);
  }

  /**
   * Whether the user manages the repo: an ADMIN manages every repo, a USER the repos a team of
   * theirs manages (RPS-2877). Without a repo only the role counts.
   */
  protected boolean canManage(final UserInfo userInfo, final @Nullable UUID repoId) {

    if (userInfo.getRole() == UserRole.ADMIN) {
      return true;
    }

    final var grants = this.teamGrants;

    return repoId != null && grants != null && grants.managesViaTeam(userInfo.getId(), repoId);
  }

  /** Authorizes a web UI API request to one repo, see {@link #authorizePanelUser}. */
  public RepoPermissionInfo authorizeUserRequest(
      final RepoInfo repoInfo, final @Nullable String authHeader, final Permission permission) {

    return this.authorizeUserRequest(repoInfo, authHeader, permission, false);
  }

  /**
   * Authorizes a web UI API request to one repo. {@code scanRead} marks a route that reads scan
   * results ({@code @RepoOperation(scanRead = true)}): a personal access token with {@code
   * scan:read} alone passes it too. It changes nothing for a login or for an anonymous caller.
   */
  public RepoPermissionInfo authorizeUserRequest(
      final RepoInfo repoInfo,
      final @Nullable String authHeader,
      final Permission permission,
      final boolean scanRead) {

    if (authHeader != null) {
      return this.authorizeRepoUser(repoInfo, authHeader, permission, scanRead);
    }

    // Auth header is null
    if (this.isPublicReadAccess(repoInfo, permission)) {
      return RepoPermissionInfo.builder()
          .repoName(repoInfo.getName())
          .description(repoInfo.getDescription())
          ._private(false)
          .digestOnlyPull(repoInfo.isDigestOnlyPull())
          .canRead(true)
          .canWrite(false)
          .canManage(false)
          .build();
    }

    throw new UnAuthorizedException(ProtocolErrorCodes.UN_AUTHORIZED);
  }

  /**
   * Authenticates and authorizes the caller of a web UI API request to a repo that does not exist,
   * as if the repo were a private one (see {@code ProtocolAuthInterceptor}). A personal access
   * token is treated as on an existing repo, so its owner gets the same answer for a missing repo
   * as for any other.
   */
  public void authorizeUnknownRepoRequest(final String authHeader, final Permission permission) {

    this.authorizeUnknownRepoRequest(authHeader, permission, false);
  }

  /** Like {@link #authorizeUnknownRepoRequest(String, Permission)} for a {@code scanRead} route. */
  public void authorizeUnknownRepoRequest(
      final String authHeader, final Permission permission, final boolean scanRead) {

    final var secret = AuthUtils.personalAccessTokenSecretOf(authHeader);

    if (secret != null) {
      this.authorizePanelPersonalAccessToken(secret, permission, scanRead, null);
      return;
    }

    this.authorizePanelUser(this.authenticateUser(authHeader), permission);
  }

  /**
   * Authorizes a personal access token on a web UI API route. The token is the Bearer value and
   * nothing else, like on the protocol routes. What it may do is its scopes intersected with the
   * owner's role, and a caller who is signed in but may not do it is answered {@code accessDenied}
   * (403), not {@code unAuthorized}: only a missing or invalid credential is a 401 there
   * (RPS-1284).
   *
   * <p>On a scan route ({@code scanRead}) a token with {@code scan:read} may read, though it holds
   * no repo scope: it reads the scan results and nothing else, and it still never writes or
   * manages.
   */
  private PermissionInfo authorizePanelPersonalAccessToken(
      final String secret,
      final Permission permission,
      final boolean scanRead,
      final @Nullable UUID repoId) {

    final var token = this.authenticateWithPat(secret);

    AuditCallerUtils.remember(
        AuditActor.accessToken(token.id(), token.username(), token.name(), token.isConnector()));

    final var managesRepo =
        this.canManage(this.userTxService.getAuthenticatedUserById(token.userId()), repoId);

    final var permissionInfo =
        PermissionInfo.builder()
            .canRead(
                scanRead && permission == Permission.READ
                    ? TokenScope.permitsScanRead(token.scopes())
                    : TokenScope.permits(token.scopes(), Permission.READ))
            .canWrite(TokenScope.permits(token.scopes(), Permission.WRITE))
            .canManage(TokenScope.permits(token.scopes(), Permission.MANAGE) && managesRepo)
            .build();

    if (!grants(permissionInfo, permission)) {
      throw new AccessNotAllowedException(ProtocolErrorCodes.ACCESS_DENIED);
    }

    this.touchPersonalAccessToken(token);

    return permissionInfo;
  }

  private static boolean grants(final PermissionInfo permissionInfo, final Permission permission) {

    return switch (permission) {
      case READ -> permissionInfo.isCanRead();
      case WRITE -> permissionInfo.isCanWrite();
      case MANAGE -> permissionInfo.isCanManage();
      default -> false;
    };
  }

  /** Authenticates a web UI API request, so a bearer token has to be a panel access token. */
  public UserInfo authenticateUser(final @Nullable String authHeader) {

    if (authHeader == null) {
      throw new UnAuthorizedException(ProtocolErrorCodes.UN_AUTHORIZED);
    }

    return switch (authHeader) {
      case final String header when isBasicToken(header) -> this.authenticateWithBasic(header);
      case final String header when isBearerToken(header) -> this.authenticateWithBearer(header);
      default -> throw new UnAuthorizedException(ProtocolErrorCodes.UN_AUTHORIZED);
    };
  }

  protected boolean isPublicReadAccess(final RepoInfo repoInfo, final Permission permission) {

    return !repoInfo.isPrivateRepo() && Permission.READ.equals(permission);
  }

  /**
   * Authorizes a personal access token presented as the secret itself: the password of a Basic
   * credential (the username is ignored, as it is for a deploy token) or a Bearer value.
   *
   * <p>A secret that starts with {@code rut-} or {@code rct-} is a personal access token and only
   * that: this method either authorizes it or throws, so it never reaches the JWT decode or the
   * password check. One that is unknown or expired counts as a failed credential against {@link
   * AuthFailureThrottle} and is answered {@code unAuthorized}. A token that is recognized but not
   * allowed (the scope does not reach the permission, or MANAGE without the ADMIN role) answers
   * {@code unAuthorized} too and is not counted, like a refused deploy token.
   *
   * <p>The token is not bound to a repo, so no repo narrows it: what it may do on any repo is its
   * scopes intersected with what its owner may do, which can only be less.
   *
   * @return {@code false} only when the secret is not a personal access token
   */
  protected boolean tryAuthorizeWithPat(final String secret, final Permission permission) {

    return this.tryAuthorizeWithPat(secret, permission, null);
  }

  /** Like {@link #tryAuthorizeWithPat(String, Permission)} on one repo, with its team grants. */
  protected boolean tryAuthorizeWithPat(
      final String secret, final Permission permission, final @Nullable UUID repoId) {

    if (!TokenType.isUserToken(secret)) {
      return false;
    }

    this.authorizePersonalAccessToken(this.authenticateWithPat(secret), permission, repoId);

    return true;
  }

  private boolean tryAuthorizeWithPatBearer(
      final String bearerToken, final Permission permission, final UUID repoId) {

    if (!TokenType.isUserToken(bearerToken)) {
      return false;
    }

    // Docker clients exchange their credentials at /v2/token first, so a raw secret handed to /v2
    // is refused there, as a raw deploy-token secret is.
    if (!this.acceptsRawDeployTokenBearer()) {
      throw this.countedUnAuthorized();
    }

    return this.tryAuthorizeWithPat(bearerToken, permission, repoId);
  }

  /**
   * Finds the live token a {@code rut-} or {@code rct-} secret belongs to. An unknown or expired
   * one is a failed credential: it is counted, and is answered like a wrong password.
   */
  protected PersonalAccessTokenInfo authenticateWithPat(final String secret) {

    final var service = this.personalAccessTokens;
    final Optional<PersonalAccessTokenInfo> found =
        service == null ? Optional.empty() : service.findByToken(secret);

    if (found.isEmpty() || found.get().isExpired()) {
      throw this.countedUnAuthorized();
    }

    return found.get();
  }

  /**
   * What a personal access token may do on a protocol route: its scopes intersected with what its
   * owner may do. A scope narrows and never widens: it cannot give MANAGE to a user who is not an
   * ADMIN (the role is read only when MANAGE is asked for, since every user reads and writes), and
   * {@code repo:manage} on a user without the role is refused.
   */
  protected void authorizePersonalAccessToken(
      final PersonalAccessTokenInfo token,
      final Permission permission,
      final @Nullable UUID repoId) {

    // The prefix keeps a connector token away from the protocol routes; this keeps it away should
    // a row of that kind ever be reached another way (RPS-2660).
    if (token.isConnector() || !TokenScope.permits(token.scopes(), permission)) {
      throw new UnAuthorizedException(ProtocolErrorCodes.UN_AUTHORIZED);
    }

    if (permission == Permission.MANAGE) {
      this.checkManage(this.userTxService.getAuthenticatedUserById(token.userId()), repoId);
    }

    this.touchPersonalAccessToken(token);

    AuditCallerUtils.remember(
        AuditActor.accessToken(token.id(), token.username(), token.name(), false));
  }

  /**
   * Mints the protocol JWT of a personal access token, for a login that exchanges one (npm, Cargo,
   * Docker). The subject is the id of the token and the type is {@link
   * AuthenticationType#PERSONAL_ACCESS_TOKEN}, so every request with it reads the token again; the
   * JWT never outlives the token. It is a protocol token: no personal access token is ever turned
   * into a panel one.
   */
  protected String createPersonalAccessTokenJwt(
      final PersonalAccessTokenInfo token, final Duration maxTimeout) {

    final var untilExpiry = Duration.between(Instant.now(), token.expirationDate());
    final var timeout = untilExpiry.compareTo(maxTimeout) < 0 ? untilExpiry : maxTimeout;

    return this.jwtUtils.createProtocolToken(
        token.id(), token.username(), timeout, AuthenticationType.PERSONAL_ACCESS_TOKEN);
  }

  protected void touchPersonalAccessToken(final PersonalAccessTokenInfo token) {

    final var service = this.personalAccessTokens;

    if (service != null) {
      service.recordUse(token);
    }
  }

  /**
   * Authorizes the JWT a personal access token was exchanged for. Its subject is the id of the
   * token, which is read again, so a revoked or expired token stops working at once, and the
   * intersection is applied again with the scopes the token has now. A token that is gone is
   * answered {@code unAuthorized} and is not counted: the JWT is one Repsy signed, not a guess.
   */
  private void authorizePersonalAccessTokenJwt(
      final String authHeader, final Permission permission, final UUID repoId) {

    final var tokenId = this.jwtUtils.extractUserId(authHeader, TokenRealm.PROTOCOL);

    this.authorizePersonalAccessToken(
        this.findLivePersonalAccessToken(tokenId)
            .orElseThrow(() -> new UnAuthorizedException(ProtocolErrorCodes.UN_AUTHORIZED)),
        permission,
        repoId);
  }

  /** The token with this id if it exists and has not expired, for a JWT minted from it. */
  protected Optional<PersonalAccessTokenInfo> findLivePersonalAccessToken(final UUID tokenId) {

    final var service = this.personalAccessTokens;

    if (service == null) {
      return Optional.empty();
    }

    return service.findById(tokenId).filter(token -> !token.isExpired());
  }

  protected boolean tryAuthorizeWithDeployToken(
      final UUID repoId, final String token, final Permission permission) {

    final var deployTokenInfoOpt = this.deployTokenService.findByRepoIdAndToken(repoId, token);

    if (deployTokenInfoOpt.isEmpty()) {
      return false;
    }

    this.authorizeDeployTokenRequest(deployTokenInfoOpt.get(), permission);

    return true;
  }

  /**
   * Authorizes the JWT of a deploy token. {@code fingerprint} is its {@code tf} claim: a JWT
   * without it, or with one that is not the current row's, was minted before the token was rotated
   * (or before RPS-2431) and is refused (RPS-2431).
   */
  public void authorizeTokenRequestTokenId(
      final UUID repoId,
      final UUID tokenId,
      final @Nullable String fingerprint,
      final Permission permission) {

    // A deploy token never manages, whatever its read-only flag says (RPS-1424).
    if (permission == Permission.MANAGE) {
      throw new UnAuthorizedException(ProtocolErrorCodes.UN_AUTHORIZED);
    }

    final var deployTokenInfo =
        this.deployTokenService
            .findByRepoIdAndTokenId(repoId, tokenId)
            .filter(token -> isCurrentDeployTokenJwt(token, fingerprint));

    if (deployTokenInfo.isEmpty()) {
      throw new UnAuthorizedException(ProtocolErrorCodes.UN_AUTHORIZED);
    }

    final var deployToken = deployTokenInfo.get();

    if (deployToken.isExpired()) {
      throw new UnAuthorizedException(ProtocolErrorCodes.DEPLOY_TOKEN_EXPIRED);
    }

    if (this.isWritePermissionRequired(permission) && deployToken.isReadOnly()) {
      throw new UnAuthorizedException(ProtocolErrorCodes.UN_AUTHORIZED);
    }

    this.deployTokenService.updateLastUsedTime(deployToken.getId());

    AuditCallerUtils.remember(AuditActor.deployToken(deployToken.getId(), deployToken.getName()));
  }

  /** Whether the {@code tf} claim of a deploy-token JWT is the fingerprint of the stored hash. */
  protected static boolean isCurrentDeployTokenJwt(
      final DeployTokenInfo deployToken, final @Nullable String fingerprint) {

    return fingerprint != null
        && MessageDigest.isEqual(
            DeployTokenFingerprintUtils.of(deployToken.getToken()).getBytes(StandardCharsets.UTF_8),
            fingerprint.getBytes(StandardCharsets.UTF_8));
  }

  protected boolean isWritePermissionRequired(final Permission permission) {

    return permission == Permission.MANAGE || permission == Permission.WRITE;
  }

  private void authorizeDeployTokenRequest(
      final DeployTokenInfo deployTokenInfo, final Permission permission) {

    if (deployTokenInfo.isExpired()) {
      throw new UnAuthorizedException(ProtocolErrorCodes.DEPLOY_TOKEN_EXPIRED);
    }

    this.authorizeDeployToken(deployTokenInfo, permission);
    this.deployTokenService.updateLastUsedTime(deployTokenInfo.getId());

    AuditCallerUtils.remember(
        AuditActor.deployToken(deployTokenInfo.getId(), deployTokenInfo.getName()));
  }

  /**
   * A deploy token reads and writes, and never manages: a request that needs {@link
   * Permission#MANAGE} (removing stored files, for example {@code npm unpublish}, RPS-1424) is
   * refused for it, read-only or not, so a CI's credential cannot delete what it published. The
   * panel offers those operations to admins only.
   */
  private void authorizeDeployToken(
      final DeployTokenInfo deployTokenInfo, final Permission permission) {

    if (permission == Permission.MANAGE) {
      throw new UnAuthorizedException(ProtocolErrorCodes.UN_AUTHORIZED);
    }

    if (this.isWritePermissionRequired(permission) && deployTokenInfo.isReadOnly()) {
      throw new UnAuthorizedException(ProtocolErrorCodes.UN_AUTHORIZED);
    }
  }

  private void authorizeJWTRequest(
      final String authHeader, final Permission permission, final UUID repoId) {

    this.authorizeUser(this.authenticateJwtUser(authHeader), permission, repoId);
  }

  /**
   * Resolves the user a protocol JWT was issued to, from the user row that is read on every request
   * anyway. The token is bound to the user's {@code token_version} (RPS-1552): a password change, a
   * username change or an admin edit moves the version on and ends every protocol token minted
   * before it, like it ends the panel's tokens. A mismatch answers {@code sessionExpired} and, like
   * an expired token, does not count against {@link AuthFailureThrottle}: the token is one Repsy
   * issued, not a guess. A token without the claim was minted before it existed and is accepted
   * until it expires.
   *
   * <p>The token is also bound to the user's id (RPS-1604): its subject must be the id of the row
   * found by the username claim. Without it, a user that was renamed or deleted and whose name
   * somebody else registered afterwards, whose {@code token_version} starts at the same 0, would
   * hand its token to the new owner of the name. Every token a user logged in with carries the id
   * as its subject, the ones of the releases before the version claim too, so the grace for those
   * is kept.
   */
  protected UserInfo authenticateJwtUser(final String authHeader) {

    final var claims = this.jwtUtils.extractProtocolUserClaims(authHeader);
    final var userInfo = this.userTxService.getAuthenticatedUserByUsername(claims.username());

    if (!claims.issuedTo(userInfo)) {
      throw new UnAuthorizedException(ErrorConstants.SESSION_EXPIRED);
    }

    AuditCallerUtils.remember(AuditActor.user(userInfo.getId(), userInfo.getUsername()));

    return userInfo;
  }

  /** Authorizes a username and password on one repo, with the user's team grants (RPS-2877). */
  protected void handleUsernamePasswordAuthentication(
      final Credentials credentials, final Permission permission, final @Nullable UUID repoId) {

    final var userInfo = this.authenticateWithPassword(credentials);

    this.authorizeUser(userInfo, permission, repoId);

    AuditCallerUtils.remember(AuditActor.user(userInfo.getId(), userInfo.getUsername()));
  }

  /**
   * Resolves the user behind a username/password pair. An unknown username, a missing username and
   * a wrong password all fail with the same {@code unAuthorized} error, so the response does not
   * reveal which usernames exist.
   */
  protected UserInfo authenticateWithPassword(final Credentials credentials) {

    final var username = credentials.getUsername();
    final var password = credentials.getPassword();

    if (password == null) {
      throw new UnAuthorizedException(ProtocolErrorCodes.UN_AUTHORIZED);
    }

    if (username == null) {
      throw this.missingUsername(password);
    }

    // A personal access token is not a password: it is never hashed against one (see
    // tryAuthorizeWithPat), so a password that looks like one is refused here, whoever the user is.
    this.rejectPersonalAccessTokenAsPassword(password);

    final var userInfo = this.userTxService.findUserInfoByUsername(username).orElse(null);

    // A password the cache remembers costs no hash check, so it is let through even for a client
    // that is blocked: a CI behind a shared address keeps working while a neighbour that sends
    // wrong passwords is refused. It is not counted, since it did not fail.
    if (userInfo == null || !this.isRemembered(userInfo, password)) {
      this.checkPassword(userInfo, password);
    }

    // RPS-2933: only after the password matched, so an unknown user stays indistinguishable: a
    // user held to SSO or suspended is 403 on every protocol. Its tokens keep working.
    this.userTxService.checkPasswordSignIn(Objects.requireNonNull(userInfo));

    // Hashes from an older algorithm or work factor are replaced now that the password is known.
    if (PasswordHasher.needsUpgrade(userInfo.getHash(), password)) {
      this.userTxService.upgradePasswordHash(userInfo, password);
    }

    return userInfo;
  }

  /**
   * The answer to a credential that has a password and no username. That is how a deploy token is
   * sent by a client with no username to give, and this point is reached only after the deploy
   * token lookup missed, so it is a guess at one (RPS-1909): it costs no hash check but counts like
   * a wrong password, and a blocked client is refused with 429. A credential with no password
   * either carries nothing to guess and is not counted.
   */
  private UnAuthorizedException missingUsername(final String password) {

    return password.isEmpty()
        ? new UnAuthorizedException(ProtocolErrorCodes.UN_AUTHORIZED)
        : this.countedUnAuthorized();
  }

  private void rejectPersonalAccessTokenAsPassword(final String password) {

    // A rat- connector token is no protocol credential at all (RPS-2660), so it is refused here
    // too, without the cost of a password check.
    if (TokenType.isPanelToken(password)) {
      throw this.countedUnAuthorized();
    }
  }

  /**
   * The password check that costs a BCrypt verification. The client is refused before it starts if
   * it has used up its failures for the window (RPS-1092), and a failed check counts against it. An
   * unknown username is counted like a wrong password, so the two stay indistinguishable (RPS-906).
   */
  private void checkPassword(final @Nullable UserInfo userInfo, final String password) {

    this.authFailureThrottle.checkAllowed();

    if (userInfo == null) {
      // Spend the time of a real check, so an unknown username is as slow as a wrong password.
      PasswordHasher.verifyDummy(password);
      this.authFailureThrottle.recordFailure();
      throw new UnAuthorizedException(ProtocolErrorCodes.UN_AUTHORIZED);
    }

    // A client that sends Basic credentials on every request would otherwise pay one BCrypt check
    // per request (RPS-1025). Only a successful check is remembered, so this path costs what it did
    // before for a wrong password.
    if (!this.verifiedPasswordCache.matches(userInfo, password)) {
      this.authFailureThrottle.recordFailure();
      throw new UnAuthorizedException(ProtocolErrorCodes.UN_AUTHORIZED);
    }
  }

  private boolean isRemembered(final UserInfo userInfo, final String password) {

    return !this.authFailureThrottle.isSaturated()
        && this.verifiedPasswordCache.isRemembered(userInfo, password);
  }

  private RepoPermissionInfo authorizeRepoUser(
      final RepoInfo repoInfo,
      final String authHeader,
      final Permission permission,
      final boolean scanRead) {

    final var secret = AuthUtils.personalAccessTokenSecretOf(authHeader);
    final var permissionInfo =
        secret != null
            ? this.authorizePanelPersonalAccessToken(secret, permission, scanRead, repoInfo.getId())
            : this.authorizePanelUser(
                this.authenticateUser(authHeader), permission, repoInfo.getId());

    return RepoPermissionInfo.builder()
        .repoName(repoInfo.getName())
        .description(repoInfo.getDescription())
        ._private(repoInfo.isPrivateRepo())
        .digestOnlyPull(repoInfo.isDigestOnlyPull())
        .canRead(permissionInfo.isCanRead())
        .canWrite(permissionInfo.isCanWrite())
        .canManage(permissionInfo.isCanManage())
        .build();
  }

  private UserInfo authenticateWithBasic(final String authHeader) {

    final var credentials = extractCredentialsFromAuthHeader(authHeader);

    // The web UI has no deploy tokens, so a missing username is no guess at one and is not counted.
    if (credentials == null || credentials.getUsername() == null) {
      throw new UnAuthorizedException(ProtocolErrorCodes.UN_AUTHORIZED);
    }

    final var userInfo = this.authenticateWithPassword(credentials);

    AuditCallerUtils.remember(AuditActor.user(userInfo.getId(), userInfo.getUsername()));

    return userInfo;
  }

  private UserInfo authenticateWithBearer(final String authHeader) {

    return this.authenticatePanelBearer(authHeader);
  }

  /**
   * Resolves the user a panel access token was issued to, for the {@code @RepoOperation} routes. It
   * applies the same two checks as {@code PanelAuthHelper}: the token's {@code token_version} must
   * be the user's (a password change, a username change or an admin edit ends the token at once,
   * not when its 30 minutes are over) and its subject must be the user's id (RPS-1604). A mismatch
   * answers {@code sessionExpired}, which makes the SPA swap the token through its refresh token,
   * and does not count against {@link AuthFailureThrottle}.
   */
  protected UserInfo authenticatePanelBearer(final String authHeader) {

    final var claims = this.jwtUtils.extractPanelClaims(authHeader);
    final var userInfo = this.userTxService.getAuthenticatedUserByUsername(claims.username());

    if (!claims.issuedTo(userInfo)) {
      throw new UnAuthorizedException(ErrorConstants.SESSION_EXPIRED);
    }

    AuditCallerUtils.remember(AuditActor.user(userInfo.getId(), userInfo.getUsername()));

    return userInfo;
  }

  /**
   * Repos have no owner or per-user access list, so an authenticated user holds READ and WRITE on
   * every repo, private ones included; "private" only means "login required". Only MANAGE needs the
   * ADMIN role. The README documents this model (RPS-939), and {@code ProtocolAuthServiceTest} pins
   * it.
   */
  private static void checkPermission(final Permission permission, final boolean canManage) {

    final var allowed =
        switch (permission) {
          // All authenticated users read and write
          case READ, WRITE -> true;
          // An admin, or a user whose team manages the repository
          case MANAGE -> canManage;
          default -> false;
        };

    if (!allowed) {
      throw new UnAuthorizedException(ProtocolErrorCodes.UN_AUTHORIZED);
    }
  }

  private void checkManage(final UserInfo userInfo, final @Nullable UUID repoId) {

    checkPermission(Permission.MANAGE, this.canManage(userInfo, repoId));
  }
}
