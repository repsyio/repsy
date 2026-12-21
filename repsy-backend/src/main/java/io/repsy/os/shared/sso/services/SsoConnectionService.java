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
import io.repsy.libs.sso.http.SsoUrlUtils;
import io.repsy.libs.sso.saml.SamlIdpMetadata;
import io.repsy.libs.sso.saml.SamlKeyService;
import io.repsy.os.generated.model.SsoConnectionForm;
import io.repsy.os.generated.model.SsoConnectionInfo;
import io.repsy.os.generated.model.SsoProtocol;
import io.repsy.os.shared.audit.constants.AuditActions;
import io.repsy.os.shared.audit.constants.AuditDetailKeys;
import io.repsy.os.shared.audit.constants.AuditTargetTypes;
import io.repsy.os.shared.audit.dtos.AuditActor;
import io.repsy.os.shared.audit.dtos.AuditTarget;
import io.repsy.os.shared.audit.services.AuditEventService;
import io.repsy.os.shared.constants.ErrorConstants;
import io.repsy.os.shared.crypto.SecretCipherService;
import io.repsy.os.shared.sso.configs.SsoHttpProperties;
import io.repsy.os.shared.sso.constants.SsoConstants;
import io.repsy.os.shared.sso.dtos.SsoConnectionSaveResult;
import io.repsy.os.shared.sso.entities.SsoConnection;
import io.repsy.os.shared.sso.repositories.SsoConnectionRepository;
import io.repsy.os.shared.sso.utils.SsoConnectionValidationUtils;
import io.repsy.os.shared.user.entities.UserRole;
import io.repsy.os.shared.user.repositories.UserRepository;
import io.repsy.protocols.shared.constants.ProtocolErrorCodes;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The single sign-on connection of the instance (RPS-2930): one at most, with its allowed e-mail
 * domains. The OIDC client secret is encrypted with {@code SSO_ENCRYPT_KEY} and never returned;
 * SAML needs the service provider key pair of the environment. Sign-in comes with RPS-2931.
 */
@Service
@RequiredArgsConstructor
public class SsoConnectionService {

  /** The target name of the connection's audit events: there is one per instance. */
  /** The target name of the audit events of the connection and of its access rules (RPS-2934). */
  static final String TARGET_NAME = "sso";

  private final SsoConnectionRepository connectionRepository;
  private final SecretCipherService cipherService;
  private final SamlKeyService samlKeyService;
  private final AuditEventService auditEventService;
  private final SsoEnforcementService enforcementService;
  private final UserRepository userRepository;
  private final SsoHttpProperties httpProperties;

  @Transactional(readOnly = true)
  public SsoConnectionInfo get() {
    return toInfo(this.requireConnection());
  }

  /** Sets up the connection, or changes the one the instance has. */
  @Transactional
  public SsoConnectionSaveResult save(final SsoConnectionForm form) {

    this.checkProtocolAvailable(form.getProtocol());

    final var existing = this.connectionRepository.findFirstBy();
    final var connection = existing.orElseGet(SsoConnection::new);
    SsoConnectionValidationUtils.validate(
        form,
        keepsSecret(connection, form),
        SsoUrlUtils.normalize(this.httpProperties.allowedHosts()));

    final var domains = SsoConnectionValidationUtils.allowedDomains(form.getAllowedDomains());
    final var wasRequired = connection.isRequireSso();

    this.apply(connection, form);
    connection.setAllowedDomains(String.join(",", domains));
    this.checkEnforceable(connection);

    final SsoConnection saved;

    try {
      saved = this.connectionRepository.saveAndFlush(connection);
    } catch (final DataIntegrityViolationException _) {
      // Another first set-up won the race: the singleton column holds one row only.
      throw new ItemAlreadyExistException(ErrorConstants.SSO_CONNECTION_EXISTS);
    }

    this.auditEventService.record(
        existing.isPresent()
            ? AuditActions.SSO_CONNECTION_UPDATE
            : AuditActions.SSO_CONNECTION_CREATE,
        target(),
        Map.of(
            AuditDetailKeys.METHOD,
            form.getProtocol().getValue().toLowerCase(Locale.ROOT),
            AuditDetailKeys.STATUS,
            form.getEnabled() ? "enabled" : "disabled"));

    if (wasRequired != saved.isRequireSso()) {
      this.auditEventService.record(
          AuditActions.SSO_ENFORCEMENT_CHANGE,
          target(),
          Map.of(AuditDetailKeys.FROM, wasRequired, AuditDetailKeys.TO, saved.isRequireSso()));
    }

    return new SsoConnectionSaveResult(toInfo(saved), existing.isEmpty());
  }

  /**
   * Refuses a connection that would lock the instance (RPS-2933, SSO decision 7): switching it on
   * while {@code SSO_DISABLED} is set, and requiring SSO without an ADMIN with a password, the
   * break-glass that signs in when the identity provider cannot.
   */
  private void checkEnforceable(final SsoConnection connection) {

    if (connection.isEnabled() && this.enforcementService.isDisabled()) {
      throw new ItemAlreadyExistException(ErrorConstants.SSO_DISABLED_BY_ENVIRONMENT);
    }

    if (SsoEnforcementService.isEnforcing(connection)
        && this.userRepository.countByRoleAndHashIsNotNull(UserRole.ADMIN) == 0) {
      throw new ItemAlreadyExistException(ProtocolErrorCodes.SSO_LAST_LOCAL_ADMIN);
    }
  }

  /**
   * Takes the IdP of the daily metadata refresh: the connection is still SAML with this metadata
   * URL, and only a change is stored and audited (as the system).
   */
  @Transactional
  public void applyMetadata(final String metadataUrl, final SamlIdpMetadata metadata) {

    final var connection =
        this.connectionRepository
            .findFirstBy()
            .filter(found -> found.getProtocol() == SsoProtocol.SAML)
            .filter(found -> metadataUrl.equals(found.getIdpMetadataUrl()));

    if (connection.isEmpty() || isSameIdp(connection.get(), metadata)) {
      return;
    }

    final var found = connection.get();
    found.setIdpEntityId(metadata.entityId());
    found.setIdpSsoUrl(metadata.ssoUrl());
    found.setIdpCertificates(metadata.certificates());

    this.auditEventService.recordAs(
        AuditActor.system(),
        AuditActions.SSO_CONNECTION_UPDATE,
        target(),
        Map.of(
            AuditDetailKeys.METHOD,
            SsoConstants.METHOD_SAML,
            AuditDetailKeys.CHANGES,
            "idpMetadata"));
  }

  private static boolean isSameIdp(final SsoConnection connection, final SamlIdpMetadata metadata) {
    return metadata.entityId().equals(connection.getIdpEntityId())
        && metadata.ssoUrl().equals(connection.getIdpSsoUrl())
        && metadata.certificates().equals(connection.getIdpCertificates());
  }

  /** Removes the connection. */
  @Transactional
  public void delete() {

    this.connectionRepository.delete(this.requireConnection());

    this.auditEventService.record(AuditActions.SSO_CONNECTION_DELETE, target());
  }

  /** OIDC needs {@code SSO_ENCRYPT_KEY} for its secret; SAML needs the SP key pair. */
  private void checkProtocolAvailable(final SsoProtocol protocol) {

    if (protocol == SsoProtocol.SAML && !this.samlKeyService.isConfigured()) {
      throw new BadRequestException(ErrorConstants.SSO_SAML_NOT_CONFIGURED);
    }

    if (protocol == SsoProtocol.OIDC
        && !this.cipherService.hasKey(SecretCipherService.SSO_KEY_ID)) {
      throw new BadRequestException(ErrorConstants.SSO_ENCRYPT_KEY_NOT_CONFIGURED);
    }
  }

  private SsoConnection requireConnection() {
    return this.connectionRepository
        .findFirstBy()
        .orElseThrow(() -> new ItemNotFoundException(ErrorConstants.SSO_CONNECTION_NOT_FOUND));
  }

  /** Copies the form onto the connection, clearing the fields of the other protocol. */
  private void apply(final SsoConnection connection, final SsoConnectionForm form) {

    connection.setProtocol(form.getProtocol());
    connection.setEnabled(form.getEnabled());

    final var requireSso = form.getRequireSso();

    if (requireSso != null) {
      connection.setRequireSso(requireSso);
    }

    if (form.getProtocol() == SsoProtocol.OIDC) {
      connection.setIssuer(trim(form.getIssuer()));
      connection.setClientId(trim(form.getClientId()));
      connection.setScopes(trim(form.getScopes()));
      connection.setGroupsClaim(trim(form.getGroupsClaim()));
      clearSaml(connection);

      final var secret = trim(form.getClientSecret());

      if (secret != null) {
        connection.setClientSecret(
            this.cipherService.encrypt(SecretCipherService.SSO_KEY_ID, secret));
      }

      return;
    }

    connection.setIdpEntityId(trim(form.getIdpEntityId()));
    connection.setIdpSsoUrl(trim(form.getIdpSsoUrl()));
    connection.setIdpCertificates(trim(form.getIdpCertificates()));
    connection.setIdpMetadataUrl(trim(form.getIdpMetadataUrl()));
    connection.setGroupsAttribute(trim(form.getGroupsAttribute()));
    clearOidc(connection);
  }

  /** Whether the stored client secret stays: an OIDC connection that stays OIDC and has one. */
  private static boolean keepsSecret(final SsoConnection connection, final SsoConnectionForm form) {
    return connection.getProtocol() == SsoProtocol.OIDC
        && connection.getClientSecret() != null
        && form.getProtocol() == SsoProtocol.OIDC;
  }

  private static void clearOidc(final SsoConnection connection) {

    connection.setIssuer(null);
    connection.setClientId(null);
    connection.setClientSecret(null);
    connection.setScopes(null);
    connection.setGroupsClaim(null);
  }

  private static void clearSaml(final SsoConnection connection) {

    connection.setIdpEntityId(null);
    connection.setIdpSsoUrl(null);
    connection.setIdpCertificates(null);
    connection.setIdpMetadataUrl(null);
    connection.setGroupsAttribute(null);
  }

  private static @Nullable String trim(final @Nullable String value) {
    return value == null || value.isBlank() ? null : value.strip();
  }

  /** The allowed domains of a stored connection. */
  static List<String> domainsOf(final SsoConnection connection) {

    final var stored = connection.getAllowedDomains();

    return stored.isEmpty() ? List.of() : Arrays.asList(stored.split(","));
  }

  private static SsoConnectionInfo toInfo(final SsoConnection connection) {

    return SsoConnectionInfo.builder()
        .id(connection.getId())
        .protocol(connection.getProtocol())
        .enabled(connection.isEnabled())
        .requireSso(connection.isRequireSso())
        .issuer(connection.getIssuer())
        .clientId(connection.getClientId())
        .clientSecretSet(connection.getClientSecret() != null)
        .scopes(connection.getScopes())
        .groupsClaim(connection.getGroupsClaim())
        .idpEntityId(connection.getIdpEntityId())
        .idpSsoUrl(connection.getIdpSsoUrl())
        .idpCertificates(connection.getIdpCertificates())
        .idpMetadataUrl(connection.getIdpMetadataUrl())
        .groupsAttribute(connection.getGroupsAttribute())
        .allowedDomains(domainsOf(connection))
        .createdAt(connection.getCreatedAt())
        .updatedAt(connection.getUpdatedAt())
        .build();
  }

  static AuditTarget target() {
    return AuditTarget.of(AuditTargetTypes.SSO_CONNECTION, TARGET_NAME);
  }
}
