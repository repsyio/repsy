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
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.repsy.os.shared.audit.configs.AuditProperties;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("AuditPurgeService")
class AuditPurgeServiceTest {

  private static final Instant NOW = Instant.parse("2026-12-09T10:00:00Z");

  private final AuditEventTxService txService = mock(AuditEventTxService.class);

  private AuditPurgeService service(final Duration retention, final int batchSize, final int max) {
    final var service =
        new AuditPurgeService(
            this.txService,
            new AuditProperties(retention, 30, new AuditProperties.Purge(batchSize, max)));
    service.setClock(Clock.fixed(NOW, ZoneOffset.UTC));
    return service;
  }

  @Test
  @DisplayName("deletes batches until one comes back short")
  void deletesUntilAShortBatch() {
    when(this.txService.purgeBatch(NOW.minus(Duration.ofDays(365)), 10)).thenReturn(10, 10, 3);

    final var deleted = this.service(Duration.ofDays(365), 10, 50).purgeExpired();

    assertThat(deleted).isEqualTo(23);
    verify(this.txService, times(3)).purgeBatch(any(), anyInt());
  }

  @Test
  @DisplayName("stops after the most batches one run may take")
  void stopsAtTheBatchLimit() {
    when(this.txService.purgeBatch(any(), anyInt())).thenReturn(5);

    final var deleted = this.service(Duration.ofDays(30), 5, 4).purgeExpired();

    assertThat(deleted).isEqualTo(20);
    verify(this.txService, times(4)).purgeBatch(any(), anyInt());
  }

  @Test
  @DisplayName("a retention of zero keeps every event")
  void zeroRetentionKeepsEverything() {

    final var deleted = this.service(Duration.ZERO, 5, 4).purgeExpired();

    assertThat(deleted).isZero();
    verify(this.txService, never()).purgeBatch(any(), anyInt());
  }
}
