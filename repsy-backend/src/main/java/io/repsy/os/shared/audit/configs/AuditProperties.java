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
package io.repsy.os.shared.audit.configs;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Settings of the audit log (RPS-2846).
 *
 * @param retention how long an event is kept; {@code 0} keeps every event forever (env {@code
 *     AUDIT_RETENTION}, default 365 days)
 * @param maxFailuresPerMinute how many failed or refused attempts one source IP may add to the log
 *     in a minute; the rest are only logged, so a password-guessing client cannot flood the table
 * @param purge the batches of the hourly purge
 */
@ConfigurationProperties(prefix = "repsy.audit")
public record AuditProperties(
    @DefaultValue("P365D") Duration retention,
    @DefaultValue("30") int maxFailuresPerMinute,
    @DefaultValue Purge purge) {

  /**
   * @param batchSize events deleted per transaction
   * @param maxBatchesPerRun transactions per run; the rest waits for the next run
   */
  public record Purge(
      @DefaultValue("1000") int batchSize, @DefaultValue("50") int maxBatchesPerRun) {}

  /** Whether events expire at all. */
  public boolean expires() {
    return !this.retention.isZero() && !this.retention.isNegative();
  }
}
