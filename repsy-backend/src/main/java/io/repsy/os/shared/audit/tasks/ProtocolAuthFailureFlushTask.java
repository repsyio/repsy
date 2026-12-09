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

import io.repsy.os.shared.audit.services.ProtocolAuthFailureAuditService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Writes the aggregated protocol auth failures whose window has passed (RPS-2847). */
@Slf4j
@Component
@RequiredArgsConstructor
public class ProtocolAuthFailureFlushTask {

  private final ProtocolAuthFailureAuditService protocolAuthFailureAuditService;

  @Scheduled(
      initialDelayString = "${repsy.audit.protocol-auth-failures.flush-interval:PT1M}",
      fixedDelayString = "${repsy.audit.protocol-auth-failures.flush-interval:PT1M}")
  public void flush() {

    try {
      this.protocolAuthFailureAuditService.flushExpired();
    } catch (final RuntimeException e) {
      log.error("Error while writing the protocol auth failures to the audit log", e);
    }
  }
}
