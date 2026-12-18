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

import io.repsy.os.shared.audit.constants.AuditActions;
import io.repsy.os.shared.audit.constants.AuditDetailKeys;
import io.repsy.os.shared.audit.services.AuditEventService;
import io.repsy.os.shared.sso.entities.SsoConnection;
import io.repsy.os.shared.sso.repositories.SsoConnectionRepository;
import io.repsy.os.shared.user.contracts.SsoRequirement;
import java.util.Map;
import java.util.UUID;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Whether the SSO connection holds the users it manages to SSO (RPS-2933), and the recovery switch
 * of a locked-out instance (SSO decision 7).
 *
 * <p>A connection that is on and requires SSO refuses the password of every user it manages:
 * password sign-in, password change and reset, and the Basic password of the protocol clients.
 * Tokens keep working. An ADMIN with a password is never managed.
 *
 * <p>{@code SSO_DISABLED=true} ({@code repsy.sso.disabled}), read at startup, switches the
 * connection off and stops requiring SSO, recorded as {@code sso.connection.disable} by the system.
 * While it is set nobody is held to SSO and the connection cannot be switched on again; once it is
 * removed the connection stays off until an ADMIN switches it on.
 */
@Slf4j
@Service
public class SsoEnforcementService implements SsoRequirement, ApplicationRunner {

  /** The {@code reason} of the {@code sso.connection.disable} event of {@code SSO_DISABLED}. */
  static final String REASON_ENVIRONMENT = "environment";

  private final SsoConnectionRepository connectionRepository;
  private final AuditEventService auditEventService;
  private final boolean disabled;

  public SsoEnforcementService(
      final SsoConnectionRepository connectionRepository,
      final AuditEventService auditEventService,
      @Value("${repsy.sso.disabled:false}") final boolean disabled) {
    this.connectionRepository = connectionRepository;
    this.auditEventService = auditEventService;
    this.disabled = disabled;
  }

  /** Whether {@code SSO_DISABLED} is set. */
  public boolean isDisabled() {
    return this.disabled;
  }

  @Override
  @Transactional(readOnly = true)
  public boolean isRequired(final UUID connectionId) {
    return !this.disabled
        && this.connectionRepository
            .findById(connectionId)
            .filter(SsoEnforcementService::isEnforcing)
            .isPresent();
  }

  /** Switches the connection off when {@code SSO_DISABLED} is set. */
  @Override
  @Transactional
  public void run(final ApplicationArguments args) {

    if (!this.disabled) {
      return;
    }

    this.connectionRepository
        .findFirstBy()
        .filter(connection -> connection.isEnabled() || connection.isRequireSso())
        .ifPresent(this::switchOff);
  }

  private void switchOff(final SsoConnection connection) {

    connection.setEnabled(false);
    connection.setRequireSso(false);

    log.warn("SSO_DISABLED is set: the single sign-on connection is switched off");

    this.auditEventService.record(
        AuditActions.SSO_CONNECTION_DISABLE,
        SsoConnectionService.target(),
        Map.of(AuditDetailKeys.REASON, REASON_ENVIRONMENT));
  }

  /** Whether a connection holds its users to SSO: it is on and requires it. */
  static boolean isEnforcing(final SsoConnection connection) {
    return connection.isEnabled() && connection.isRequireSso();
  }
}
