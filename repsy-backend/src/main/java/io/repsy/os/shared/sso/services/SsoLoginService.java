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

import com.nimbusds.oauth2.sdk.pkce.CodeVerifier;
import com.nimbusds.openid.connect.sdk.Nonce;
import io.repsy.libs.sso.SsoProtocolException;
import io.repsy.libs.sso.oidc.OidcConnectionInfo;
import io.repsy.libs.sso.oidc.OidcService;
import io.repsy.os.generated.model.SsoProtocol;
import io.repsy.os.generated.model.SsoStatusInfo;
import io.repsy.os.shared.audit.constants.AuditActions;
import io.repsy.os.shared.audit.constants.AuditDetailKeys;
import io.repsy.os.shared.audit.constants.AuditTargetTypes;
import io.repsy.os.shared.audit.dtos.AuditActor;
import io.repsy.os.shared.audit.dtos.AuditOutcome;
import io.repsy.os.shared.audit.dtos.AuditTarget;
import io.repsy.os.shared.audit.services.AuditEventService;
import io.repsy.os.shared.crypto.SecretCipherException;
import io.repsy.os.shared.crypto.SecretCipherService;
import io.repsy.os.shared.sso.constants.SsoConstants;
import io.repsy.os.shared.sso.dtos.SsoLoginException;
import io.repsy.os.shared.sso.dtos.SsoSignInOutcome;
import io.repsy.os.shared.sso.entities.SsoConnection;
import io.repsy.os.shared.sso.entities.SsoLoginRequest;
import io.repsy.os.shared.sso.repositories.SsoConnectionRepository;
import io.repsy.os.shared.sso.utils.SsoTokenUtils;
import io.repsy.protocols.shared.constants.ProtocolErrorCodes;
import java.net.URI;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Supplier;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.web.util.UriComponentsBuilder;

/**
 * The OIDC sign-in through the instance's SSO connection (RPS-2931): the start and the IdP's
 * answer. The protocol is {@link OidcService} of {@code libs/sso}; the hand-off exchange and the
 * link are {@link SsoSessionService}.
 *
 * <p>No token is ever put in a URL: the callback sends the browser to the panel's {@code
 * /sso/callback} with a one-time code ({@code rsc-}, 60 seconds), which the panel exchanges for the
 * user's tokens. A refused sign-in sends it there with {@code error} only and is recorded as a
 * failed {@code auth.login}. An SSO sign-in asks for no second factor: the IdP is responsible for
 * it.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SsoLoginService {

  private static final String PANEL_CALLBACK = "/sso/callback";
  private static final String ERROR = "error";
  private static final int MAX_RETURN_URL = 2048;
  private static final int MAX_REASON = 200;

  private final SsoConnectionRepository connectionRepository;
  private final SsoLoginTxService txService;
  private final OidcService oidcService;
  private final SecretCipherService secretCipherService;
  private final AuditEventService auditEventService;

  /**
   * Whether the sign-in page offers SSO: only for a connection that is on, named by its protocol.
   * Nothing else about the connection is told.
   */
  public SsoStatusInfo status() {
    return this.connectionRepository
        .findFirstBy()
        .filter(SsoConnection::isEnabled)
        .map(connection -> new SsoStatusInfo(true, connection.getProtocol()))
        .orElseGet(() -> new SsoStatusInfo(false, null));
  }

  /**
   * Stores a sign-in and answers the URL the browser goes to: the IdP, or the panel with {@code
   * error} when SSO is not set up ({@code ssoNotConfigured}), is off ({@code
   * ssoConnectionDisabled}) or the IdP cannot be reached ({@code ssoIdpError}).
   */
  public URI start(final URI redirectUri, final @Nullable String returnUrl) {

    final var connection = this.connectionRepository.findFirstBy();

    if (connection.isEmpty()) {
      return panelError(ProtocolErrorCodes.SSO_NOT_CONFIGURED);
    }

    return this.refusing(
        connection.get(), () -> this.redirectToIdp(connection.get(), redirectUri, returnUrl));
  }

  /** Finishes a sign-in and answers where the browser goes next: always the panel. */
  public URI callback(
      final @Nullable String state, final @Nullable String code, final @Nullable String error) {

    final var request =
        state == null ? Optional.<SsoLoginRequest>empty() : this.txService.consumeRequest(state);
    final var connection =
        request.flatMap(started -> this.txService.findConnection(started.getConnectionId()));

    if (request.isEmpty() || connection.isEmpty()) {
      log.info("An SSO callback named an unknown or expired state");
      this.recordRefusal(ProtocolErrorCodes.SSO_STATE_INVALID, "unknown or expired state");
      return panelError(ProtocolErrorCodes.SSO_STATE_INVALID);
    }

    return this.refusing(
        connection.get(), () -> this.finish(connection.get(), request.get(), code, error));
  }

  private URI redirectToIdp(
      final SsoConnection connection, final URI redirectUri, final @Nullable String returnUrl) {

    checkUsable(connection);

    final var info = this.info(connection);
    final var metadata = this.oidcService.discover(info.issuer());
    final var state = SsoTokenUtils.generate(SsoConstants.STATE_PREFIX);
    final var nonce = new Nonce().getValue();
    final var verifier = new CodeVerifier();

    this.txService.saveRequest(
        connection,
        state,
        nonce,
        verifier.getValue(),
        redirectUri.toString(),
        safeReturnUrl(returnUrl));

    return this.oidcService.authorizationUri(metadata, info, redirectUri, state, nonce, verifier);
  }

  private URI finish(
      final SsoConnection connection,
      final SsoLoginRequest request,
      final @Nullable String code,
      final @Nullable String error) {

    if (error != null || code == null) {
      throw new SsoLoginException(
          ProtocolErrorCodes.SSO_IDP_ERROR,
          "the IdP answered " + Objects.requireNonNullElse(error, "no code"));
    }

    checkUsable(connection);

    final var info = this.info(connection);
    final var claims =
        this.oidcService.signIn(
            this.oidcService.discover(info.issuer()),
            info,
            URI.create(request.getRedirectUri()),
            code,
            new CodeVerifier(request.getCodeVerifier()),
            nonce -> SsoTokenUtils.hash(nonce).equals(request.getNonceHash()));

    return this.redirectFor(this.txService.signIn(connection, claims), request.getReturnUrl());
  }

  /** Runs a step of the sign-in; a refusal sends the browser to the panel and is audited. */
  private URI refusing(final SsoConnection connection, final Supplier<URI> step) {

    try {
      return step.get();
    } catch (final SsoProtocolException e) {
      return this.refused(SsoLoginException.of(e));
    } catch (final SsoLoginException e) {
      return this.refused(e);
    } catch (final SecretCipherException _) {
      log.warn("The client secret of SSO connection {} cannot be read", connection.getId());
      return this.refused(
          new SsoLoginException(ProtocolErrorCodes.SSO_NOT_CONFIGURED, "client secret unreadable"));
    }
  }

  private URI refused(final SsoLoginException e) {
    this.recordRefusal(e.code(), e.reason());
    return panelError(e.code());
  }

  private URI redirectFor(final SsoSignInOutcome outcome, final @Nullable String returnUrl) {

    final var userId = outcome.userId();

    if (userId == null) {
      this.recordRefusal(ProtocolErrorCodes.SSO_LINK_REQUIRED, "existing user");
      return UriComponentsBuilder.fromPath(PANEL_CALLBACK)
          .queryParam(ERROR, ProtocolErrorCodes.SSO_LINK_REQUIRED)
          .queryParam("link", outcome.linkToken())
          .build()
          .encode()
          .toUri();
    }

    final var builder =
        UriComponentsBuilder.fromPath(PANEL_CALLBACK)
            .queryParam("code", this.txService.createHandoff(userId));

    if (returnUrl != null) {
      builder.queryParam("returnUrl", returnUrl);
    }

    return builder.build().encode().toUri();
  }

  private OidcConnectionInfo info(final SsoConnection connection) {
    return new OidcConnectionInfo(
        Objects.requireNonNull(connection.getIssuer()),
        Objects.requireNonNull(connection.getClientId()),
        Objects.requireNonNull(this.secretCipherService.decrypt(connection.getClientSecret())),
        connection.getScopes(),
        connection.getGroupsClaim());
  }

  /** Refuses a connection that is off, and SAML, whose sign-in is RPS-2932. */
  private static void checkUsable(final SsoConnection connection) {

    if (!connection.isEnabled()) {
      throw new SsoLoginException(ProtocolErrorCodes.SSO_CONNECTION_DISABLED, "connection off");
    }

    if (connection.getProtocol() != SsoProtocol.OIDC) {
      throw new SsoLoginException(ProtocolErrorCodes.SSO_NOT_CONFIGURED, "not an OIDC connection");
    }
  }

  private void recordRefusal(final String code, final String reason) {

    final var detail = code + ": " + reason;

    this.auditEventService.recordFailure(
        AuditActor.anonymous(),
        AuditActions.AUTH_LOGIN,
        AuditTarget.of(AuditTargetTypes.SSO_CONNECTION, SsoConstants.AUDIT_TARGET),
        AuditOutcome.FAILED,
        Map.of(
            AuditDetailKeys.METHOD,
            SsoConstants.METHOD_OIDC,
            AuditDetailKeys.REASON,
            detail.length() > MAX_REASON ? detail.substring(0, MAX_REASON) : detail));
  }

  private static URI panelError(final String code) {
    return UriComponentsBuilder.fromPath(PANEL_CALLBACK)
        .queryParam(ERROR, code)
        .build()
        .encode()
        .toUri();
  }

  /** Only a path of the panel: never another origin, so the sign-in is no open redirect. */
  static @Nullable String safeReturnUrl(final @Nullable String returnUrl) {

    if (returnUrl == null
        || returnUrl.length() > MAX_RETURN_URL
        || !returnUrl.startsWith("/")
        || returnUrl.startsWith("//")
        || returnUrl.contains("\\")) {
      return null;
    }

    return returnUrl;
  }
}
