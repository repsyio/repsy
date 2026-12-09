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
package io.repsy.os.shared.audit.services;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import io.repsy.os.shared.audit.constants.AuditActions;
import io.repsy.os.shared.audit.constants.AuditDetailKeys;
import io.repsy.os.shared.audit.dtos.AuditActor;
import io.repsy.os.shared.audit.dtos.AuditActorType;
import io.repsy.os.shared.audit.dtos.AuditChannel;
import io.repsy.os.shared.audit.dtos.AuditTarget;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

@DisplayName("ProtocolAuthFailureAuditService")
class ProtocolAuthFailureAuditServiceTest {

  private static final Instant START = Instant.parse("2026-12-09T10:00:00Z");
  private static final UUID REPO_ID = UUID.randomUUID();
  private static final String REPO_NAME = "libs";

  private final AuditEventService auditEventService = mock(AuditEventService.class);
  private final ProtocolAuthFailureAuditService service =
      new ProtocolAuthFailureAuditService(this.auditEventService);

  @AfterEach
  void clearRequest() {
    RequestContextHolder.resetRequestAttributes();
  }

  private void at(final Instant now) {
    this.service.setClock(Clock.fixed(now, ZoneOffset.UTC));
  }

  private static void requestFrom(final String remoteAddr) {
    final var request = new MockHttpServletRequest();
    request.setRemoteAddr(remoteAddr);
    request.addHeader("User-Agent", "maven/3.9");
    RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
  }

  @Test
  @DisplayName("a burst from one address on one repo is written once, with its count")
  void burstIsOneEvent() {
    requestFrom("198.51.100.1");
    this.at(START);
    this.service.count(REPO_ID, REPO_NAME);
    this.at(START.plusSeconds(30));
    this.service.count(REPO_ID, REPO_NAME);
    this.service.count(REPO_ID, REPO_NAME);
    RequestContextHolder.resetRequestAttributes();

    this.at(START.plus(ProtocolAuthFailureAuditService.WINDOW).plusSeconds(1));
    final var written = this.service.flushExpired();

    @SuppressWarnings("unchecked")
    final ArgumentCaptor<Map<String, Object>> details = ArgumentCaptor.forClass(Map.class);
    verify(this.auditEventService)
        .recordAggregatedFailure(
            any(AuditActor.class),
            anyString(),
            any(AuditTarget.class),
            any(),
            any(),
            details.capture());
    assertThat(written).isEqualTo(1);
    assertThat(details.getValue())
        .containsEntry(AuditDetailKeys.COUNT, 3)
        .containsEntry(AuditDetailKeys.FIRST_AT, START.toString())
        .containsEntry(AuditDetailKeys.LAST_AT, START.plusSeconds(30).toString());
    assertThat(this.service.trackedWindows()).isZero();
  }

  @Test
  @DisplayName(
      "the event names the repo, the address and the agent, as an anonymous protocol caller")
  void eventNamesRepoAndClient() {
    requestFrom("198.51.100.2");
    this.at(START);
    this.service.count(REPO_ID, REPO_NAME);
    RequestContextHolder.resetRequestAttributes();

    this.service.flushAll();

    final var actor = ArgumentCaptor.forClass(AuditActor.class);
    final var target = ArgumentCaptor.forClass(AuditTarget.class);
    verify(this.auditEventService)
        .recordAggregatedFailure(
            actor.capture(),
            eq(AuditActions.AUTH_PROTOCOL_LOGIN),
            target.capture(),
            eq("198.51.100.2"),
            eq("maven/3.9"),
            anyMap());
    assertThat(actor.getValue().type()).isEqualTo(AuditActorType.ANONYMOUS);
    assertThat(actor.getValue().channel()).isEqualTo(AuditChannel.PROTOCOL);
    assertThat(target.getValue()).isEqualTo(AuditTarget.repo(REPO_ID, REPO_NAME));
  }

  @Test
  @DisplayName("a window that has not passed is not written yet")
  void openWindowWaits() {
    requestFrom("198.51.100.3");
    this.at(START);
    this.service.count(REPO_ID, REPO_NAME);

    this.at(START.plusSeconds(60));

    assertThat(this.service.flushExpired()).isZero();
    verify(this.auditEventService, never())
        .recordAggregatedFailure(any(), anyString(), any(), any(), any(), anyMap());
  }

  @Test
  @DisplayName("two addresses, or two repos, are two events")
  void addressesAndReposAreSeparate() {
    this.at(START);
    requestFrom("198.51.100.4");
    this.service.count(REPO_ID, REPO_NAME);
    this.service.count(UUID.randomUUID(), "other");
    requestFrom("198.51.100.5");
    this.service.count(REPO_ID, REPO_NAME);
    RequestContextHolder.resetRequestAttributes();

    assertThat(this.service.flushAll()).isEqualTo(3);
    verify(this.auditEventService, times(3))
        .recordAggregatedFailure(any(), anyString(), any(), any(), any(), anyMap());
  }
}
