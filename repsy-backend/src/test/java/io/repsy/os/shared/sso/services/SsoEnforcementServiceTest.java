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
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.repsy.os.generated.model.SsoProtocol;
import io.repsy.os.shared.audit.constants.AuditActions;
import io.repsy.os.shared.audit.dtos.AuditTarget;
import io.repsy.os.shared.audit.services.AuditEventService;
import io.repsy.os.shared.sso.entities.SsoConnection;
import io.repsy.os.shared.sso.repositories.SsoConnectionRepository;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.DefaultApplicationArguments;

@DisplayName("SsoEnforcementService: require SSO and the SSO_DISABLED switch (RPS-2933)")
class SsoEnforcementServiceTest {

  private final SsoConnectionRepository repository = mock(SsoConnectionRepository.class);
  private final AuditEventService audit = mock(AuditEventService.class);

  private static SsoConnection connection(final boolean enabled, final boolean requireSso) {
    final var connection = new SsoConnection();
    connection.setId(UUID.randomUUID());
    connection.setProtocol(SsoProtocol.OIDC);
    connection.setEnabled(enabled);
    connection.setRequireSso(requireSso);
    return connection;
  }

  @Test
  @DisplayName("SSO_DISABLED at startup switches the connection off and records it")
  void disabledSwitchesTheConnectionOff() {
    final var stored = connection(true, true);
    when(this.repository.findFirstBy()).thenReturn(Optional.of(stored));
    final var service = new SsoEnforcementService(this.repository, this.audit, true);

    service.run(new DefaultApplicationArguments());

    assertThat(stored.isEnabled()).isFalse();
    assertThat(stored.isRequireSso()).isFalse();
    verify(this.audit)
        .record(
            AuditActions.SSO_CONNECTION_DISABLE,
            SsoConnectionService.target(),
            Map.of("reason", SsoEnforcementService.REASON_ENVIRONMENT));
  }

  @Test
  @DisplayName("without SSO_DISABLED the startup leaves the connection as it is")
  void notDisabledChangesNothing() {
    final var stored = connection(true, true);
    when(this.repository.findFirstBy()).thenReturn(Optional.of(stored));
    final var service = new SsoEnforcementService(this.repository, this.audit, false);

    service.run(new DefaultApplicationArguments());

    assertThat(stored.isEnabled()).isTrue();
    assertThat(service.isDisabled()).isFalse();
    verify(this.audit, never()).record(anyString(), any(AuditTarget.class), anyMap());
  }

  @Test
  @DisplayName("a connection that is already off records nothing")
  void alreadyOffRecordsNothing() {
    when(this.repository.findFirstBy()).thenReturn(Optional.of(connection(false, false)));

    new SsoEnforcementService(this.repository, this.audit, true)
        .run(new DefaultApplicationArguments());

    verify(this.audit, never()).record(anyString(), any(AuditTarget.class), anyMap());
  }

  @Test
  @DisplayName("SSO is required only of a connection that is on, requires it and is not disabled")
  void isRequired() {
    final var on = connection(true, true);
    final var notRequired = connection(true, false);
    final var off = connection(false, true);
    for (final var stored : new SsoConnection[] {on, notRequired, off}) {
      when(this.repository.findById(stored.getId())).thenReturn(Optional.of(stored));
    }
    final var service = new SsoEnforcementService(this.repository, this.audit, false);

    assertThat(service.isRequired(on.getId())).isTrue();
    assertThat(service.isRequired(notRequired.getId())).isFalse();
    assertThat(service.isRequired(off.getId())).isFalse();
    assertThat(service.isRequired(UUID.randomUUID())).isFalse();
    assertThat(new SsoEnforcementService(this.repository, this.audit, true).isRequired(on.getId()))
        .isFalse();
  }
}
