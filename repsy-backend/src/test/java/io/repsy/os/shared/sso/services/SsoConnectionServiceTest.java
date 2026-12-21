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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.repsy.core.error_handling.exceptions.BadRequestException;
import io.repsy.core.error_handling.exceptions.ItemAlreadyExistException;
import io.repsy.libs.sso.saml.SamlKeyService;
import io.repsy.os.generated.model.SsoConnectionForm;
import io.repsy.os.generated.model.SsoProtocol;
import io.repsy.os.shared.audit.dtos.AuditTarget;
import io.repsy.os.shared.audit.services.AuditEventService;
import io.repsy.os.shared.crypto.CryptoProperties;
import io.repsy.os.shared.crypto.SecretCipherService;
import io.repsy.os.shared.sso.SsoTestCertificates;
import io.repsy.os.shared.sso.configs.SsoHttpProperties;
import io.repsy.os.shared.sso.entities.SsoConnection;
import io.repsy.os.shared.sso.repositories.SsoConnectionRepository;
import io.repsy.os.shared.user.entities.UserRole;
import io.repsy.os.shared.user.repositories.UserRepository;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;

/** The paths of the SSO connection service the integration test cannot reach (RPS-2930). */
@DisplayName("SsoConnectionService")
class SsoConnectionServiceTest {

  private static final String KEY = "rvK/9hTFGOLTeYSBALRxl4zjxdlW/NxHacLIN4fGCJM=";

  private final SsoConnectionRepository repository = mock(SsoConnectionRepository.class);
  private final SamlKeyService samlKeyService = mock(SamlKeyService.class);
  private final AuditEventService auditEventService = mock(AuditEventService.class);
  private final UserRepository userRepository = mock(UserRepository.class);

  private SsoConnectionService service(final Map<String, String> keys) {
    when(this.userRepository.countByRoleAndHashIsNotNull(UserRole.ADMIN)).thenReturn(1L);
    return new SsoConnectionService(
        this.repository,
        new SecretCipherService(new CryptoProperties(keys)),
        this.samlKeyService,
        this.auditEventService,
        new SsoEnforcementService(this.repository, this.auditEventService, false),
        this.userRepository,
        new SsoHttpProperties(List.of()));
  }

  private static SsoConnectionForm saml() {
    return SsoConnectionForm.builder()
        .protocol(SsoProtocol.SAML)
        .enabled(true)
        .idpEntityId("https://idp.example.com/saml")
        .idpSsoUrl("https://idp.example.com/sso")
        .idpCertificates(SsoTestCertificates.IDP_CERTIFICATE)
        .groupsAttribute("groups")
        .build();
  }

  private static SsoConnectionForm oidc() {
    return SsoConnectionForm.builder()
        .protocol(SsoProtocol.OIDC)
        .enabled(true)
        .issuer("https://idp.example.com")
        .clientId("repsy")
        .clientSecret("s3cret")
        .build();
  }

  private static SsoConnection storedOidc() {
    final var connection = new SsoConnection();
    connection.setId(UUID.randomUUID());
    connection.setProtocol(SsoProtocol.OIDC);
    connection.setIssuer("https://idp.example.com");
    connection.setClientId("repsy");
    connection.setClientSecret("v1:sso:stored");
    connection.setRequireSso(true);
    connection.setAllowedDomains("example.com");
    connection.setCreatedAt(Instant.now());
    connection.setUpdatedAt(Instant.now());
    return connection;
  }

  @Test
  @DisplayName("OIDC without SSO_ENCRYPT_KEY is 400 ssoEncryptKeyNotConfigured")
  void oidcNeedsTheKey() {
    final var service = this.service(Map.of());
    final var form = oidc();

    assertThatThrownBy(() -> service.save(form))
        .isInstanceOf(BadRequestException.class)
        .hasMessageContaining("ssoEncryptKeyNotConfigured");
  }

  @Test
  @DisplayName("SAML without the service provider key pair is 400 ssoSamlNotConfigured")
  void samlNeedsTheSpKey() {
    final var service = this.service(Map.of());
    final var form = saml();

    assertThatThrownBy(() -> service.save(form))
        .isInstanceOf(BadRequestException.class)
        .hasMessageContaining("ssoSamlNotConfigured");
  }

  @Test
  @DisplayName("a switch to SAML clears the OIDC fields and keeps require SSO when left out")
  void switchesToSaml() {
    final var stored = storedOidc();
    when(this.samlKeyService.isConfigured()).thenReturn(true);
    when(this.repository.findFirstBy()).thenReturn(Optional.of(stored));
    when(this.repository.saveAndFlush(stored)).thenReturn(stored);

    final var result = this.service(Map.of()).save(saml());

    assertThat(result.created()).isFalse();
    assertThat(result.info().getProtocol()).isEqualTo(SsoProtocol.SAML);
    assertThat(result.info().getRequireSso()).isTrue();
    assertThat(result.info().getClientSecretSet()).isFalse();
    assertThat(result.info().getIssuer()).isNull();
    assertThat(result.info().getGroupsAttribute()).isEqualTo("groups");
    assertThat(result.info().getAllowedDomains()).isEmpty();
    verify(this.auditEventService)
        .record(eq("sso.connection.update"), any(AuditTarget.class), anyMap());
  }

  @Test
  @DisplayName("a switch from SAML to OIDC needs a secret")
  void aSwitchToOidcNeedsASecret() {
    final var stored = storedOidc();
    stored.setProtocol(SsoProtocol.SAML);
    when(this.repository.findFirstBy()).thenReturn(Optional.of(stored));
    final var service = this.service(Map.of("sso", KEY));
    final var form = oidc();
    form.setClientSecret(null);

    assertThatThrownBy(() -> service.save(form))
        .isInstanceOf(jakarta.validation.ValidationException.class);
  }

  @Test
  @DisplayName("a first set-up that loses the race is 409 ssoConnectionExists")
  void aLostRaceIsAConflict() {
    when(this.repository.findFirstBy()).thenReturn(Optional.empty());
    when(this.repository.saveAndFlush(any(SsoConnection.class)))
        .thenThrow(new DataIntegrityViolationException("uk_sso_connection__singleton"));
    final var service = this.service(Map.of("sso", KEY));
    final var form = oidc();

    assertThatThrownBy(() -> service.save(form))
        .isInstanceOf(ItemAlreadyExistException.class)
        .hasMessageContaining("ssoConnectionExists");
  }
}
