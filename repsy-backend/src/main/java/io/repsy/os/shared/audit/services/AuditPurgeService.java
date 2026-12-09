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

import io.repsy.os.shared.audit.configs.AuditProperties;
import java.time.Clock;
import java.time.Instant;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

/**
 * Deletes the audit events older than {@code repsy.audit.retention} (RPS-2846), in batches of
 * {@code purge.batch-size}, at most {@code purge.max-batches-per-run} of them per run, each in a
 * transaction of its own so no run holds a long lock. A retention of {@code 0} keeps every event.
 */
@Slf4j
@Service
public class AuditPurgeService {

  private final AuditEventTxService auditEventTxService;
  private final AuditProperties properties;

  private Clock clock = Clock.systemUTC();

  public AuditPurgeService(
      final AuditEventTxService auditEventTxService, final AuditProperties properties) {
    this.auditEventTxService = auditEventTxService;
    this.properties = properties;
  }

  /** For tests that move time. */
  @Autowired(required = false)
  void setClock(final @Nullable Clock clock) {
    if (clock != null) {
      this.clock = clock;
    }
  }

  /** Runs one purge and returns how many events it deleted. */
  public long purgeExpired() {

    if (!this.properties.expires()) {
      return 0;
    }

    final var cutoff = Instant.now(this.clock).minus(this.properties.retention());
    final var purge = this.properties.purge();

    long deleted = 0;

    for (var batch = 0; batch < purge.maxBatchesPerRun(); batch++) {
      final var count = this.auditEventTxService.purgeBatch(cutoff, purge.batchSize());
      deleted += count;

      if (count < purge.batchSize()) {
        break;
      }
    }

    if (deleted > 0) {
      log.info("Purged {} audit events created before {}", deleted, cutoff);
    }

    return deleted;
  }
}
