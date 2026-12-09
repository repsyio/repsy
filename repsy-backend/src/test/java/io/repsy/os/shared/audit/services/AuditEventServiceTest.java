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
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import io.repsy.os.shared.audit.configs.AuditProperties;
import io.repsy.os.shared.audit.constants.AuditDetailKeys;
import io.repsy.os.shared.audit.constants.AuditTargetTypes;
import io.repsy.os.shared.audit.dtos.AuditActor;
import io.repsy.os.shared.audit.dtos.AuditActorType;
import io.repsy.os.shared.audit.dtos.AuditChannel;
import io.repsy.os.shared.audit.dtos.AuditOutcome;
import io.repsy.os.shared.audit.dtos.AuditTarget;
import io.repsy.os.shared.audit.entities.AuditEvent;
import io.repsy.os.shared.audit.utils.AuditCallerUtils;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import tools.jackson.databind.json.JsonMapper;

@DisplayName("AuditEventService")
class AuditEventServiceTest {

  private static final Instant NOW = Instant.parse("2026-12-09T10:00:30Z");
  private static final AuditTarget TARGET = AuditTarget.of(AuditTargetTypes.USER, "alice");

  private final AuditEventTxService txService = mock(AuditEventTxService.class);

  private AuditEventService service(final int maxFailuresPerMinute, final Instant now) {

    final var service =
        new AuditEventService(
            this.txService,
            JsonMapper.builder().build(),
            new AuditProperties(
                Duration.ofDays(365), maxFailuresPerMinute, new AuditProperties.Purge(1000, 50)));
    service.setClock(Clock.fixed(now, ZoneOffset.UTC));
    return service;
  }

  private static MockHttpServletRequest request(final String remoteAddr) {

    final var request = new MockHttpServletRequest();
    request.setRemoteAddr(remoteAddr);
    request.addHeader("User-Agent", "curl/8.0");
    RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
    return request;
  }

  private AuditEvent saved() {
    final var captor = ArgumentCaptor.forClass(AuditEvent.class);
    verify(this.txService).save(captor.capture());
    return captor.getValue();
  }

  @AfterEach
  void clearRequest() {
    RequestContextHolder.resetRequestAttributes();
  }

  @Test
  @DisplayName("record stores the caller of the request, its address and its user agent")
  void recordsTheCallerOfTheRequest() {
    request("203.0.113.7");
    final var userId = UUID.randomUUID();
    AuditCallerUtils.remember(AuditActor.user(userId, "bob"));

    this.service(30, NOW).record("user.create", TARGET, Map.of(AuditDetailKeys.ROLE, "ADMIN"));

    final var event = this.saved();
    assertThat(event.getActorType()).isEqualTo(AuditActorType.USER);
    assertThat(event.getActorId()).isEqualTo(userId);
    assertThat(event.getActorName()).isEqualTo("bob");
    assertThat(event.getChannel()).isEqualTo(AuditChannel.PANEL);
    assertThat(event.getSourceIp()).isEqualTo("203.0.113.7");
    assertThat(event.getUserAgent()).isEqualTo("curl/8.0");
    assertThat(event.getOutcome()).isEqualTo(AuditOutcome.SUCCESS);
    assertThat(event.getCreatedAt()).isEqualTo(NOW);
    assertThat(event.getDetails()).isEqualTo("{\"role\":\"ADMIN\"}");
  }

  @Test
  @DisplayName("record outside a request is the system, on the scheduler channel")
  void recordsTheSystemOutsideARequest() {

    this.service(30, NOW).record("retention-policy.run", TARGET);

    final var event = this.saved();
    assertThat(event.getActorType()).isEqualTo(AuditActorType.SYSTEM);
    assertThat(event.getChannel()).isEqualTo(AuditChannel.SCHEDULER);
    assertThat(event.getSourceIp()).isNull();
    assertThat(event.getDetails()).isNull();
  }

  @Test
  @DisplayName("record in a request without a known caller is anonymous")
  void recordsAnonymousWithoutACaller() {
    request("198.51.100.1");

    this.service(30, NOW).record("auth.logout", TARGET);

    assertThat(this.saved().getActorType()).isEqualTo(AuditActorType.ANONYMOUS);
  }

  @Test
  @DisplayName("a detail key outside the allow-list is refused")
  void refusesAnUnknownDetailKey() {
    final var service = this.service(30, NOW);
    final Map<String, Object> details = Map.of("password", "hunter2");

    assertThatThrownBy(() -> service.toJson(details)).isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  @DisplayName("a long detail value is cut, and details that are too long become a marker")
  void boundsTheDetails() {
    final var service = this.service(30, NOW);

    final var cut = service.toJson(Map.of(AuditDetailKeys.REASON, "x".repeat(1000)));

    assertThat(cut).hasSize("{\"reason\":\"\"}".length() + 255);

    final var big =
        service.toJson(
            Map.of(
                AuditDetailKeys.CHANGES,
                IntStream.range(0, 40)
                    .boxed()
                    .collect(Collectors.toMap(String::valueOf, i -> "w".repeat(200)))));

    assertThat(big).isEqualTo(AuditEventService.TRUNCATED_DETAILS);
  }

  @Test
  @DisplayName("failures are capped per source address and minute")
  void capsFailuresPerAddress() {
    final var service = this.service(2, NOW);
    final var actor = AuditActor.claimed(null, "mallory");

    request("192.0.2.1");
    for (var i = 0; i < 3; i++) {
      service.recordFailure(actor, "auth.login", TARGET, AuditOutcome.FAILED, Map.of());
    }

    request("192.0.2.2");
    service.recordFailure(actor, "auth.login", TARGET, AuditOutcome.FAILED, Map.of());

    verify(this.txService, times(3)).saveInNewTransaction(any());
  }

  @Test
  @DisplayName("the failure cap starts again in the next minute")
  void capResetsEveryMinute() {
    final var actor = AuditActor.claimed(null, "mallory");
    request("192.0.2.3");

    final var service = this.service(1, NOW);
    service.recordFailure(actor, "auth.login", TARGET, AuditOutcome.FAILED, Map.of());
    service.recordFailure(actor, "auth.login", TARGET, AuditOutcome.FAILED, Map.of());
    service.setClock(Clock.fixed(NOW.plusSeconds(60), ZoneOffset.UTC));
    service.recordFailure(actor, "auth.login", TARGET, AuditOutcome.FAILED, Map.of());

    verify(this.txService, times(2)).saveInNewTransaction(any());
  }

  @Test
  @DisplayName("a failure that cannot be stored does not fail the caller")
  void failureNeverThrows() {
    doThrow(new IllegalStateException("database down"))
        .when(this.txService)
        .saveInNewTransaction(any());
    final var service = this.service(30, NOW);
    final var actor = AuditActor.claimed(null, "mallory");

    service.recordFailure(actor, "auth.login", TARGET, AuditOutcome.FAILED, Map.of());

    verify(this.txService, never()).save(any());
  }
}
