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
package io.repsy.os.shared.audit.tasks;

import io.repsy.os.config.async.MaintenanceTaskExecutorConfig;
import io.repsy.os.shared.audit.services.AuditPurgeService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Async;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Deletes the expired audit events every {@code repsy.audit.purge.interval} (an hour) (RPS-2846).
 * See {@link AuditPurgeService}.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class AuditPurgeTask {

  private final AuditPurgeService auditPurgeService;

  @Async(MaintenanceTaskExecutorConfig.BEAN_NAME)
  @Scheduled(
      initialDelayString = "${repsy.audit.purge.initial-delay:PT5M}",
      fixedDelayString = "${repsy.audit.purge.interval:PT1H}")
  public void purge() {

    try {
      this.auditPurgeService.purgeExpired();
    } catch (final RuntimeException e) {
      log.error("Error during the audit event purge", e);
    }
  }
}
