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

import io.repsy.os.shared.audit.entities.AuditEvent;
import io.repsy.os.shared.audit.repositories.AuditEventRepository;
import java.time.Instant;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** The transactional persistence of the audit log (RPS-2846). */
@Service
@RequiredArgsConstructor
public class AuditEventTxService {

  private final AuditEventRepository auditEventRepository;

  /**
   * Saves the event of a change in the change's own transaction, so a committed change always has
   * its event and a rolled-back one has none. Without a transaction it opens one.
   */
  @Transactional
  public void save(final AuditEvent event) {
    this.auditEventRepository.save(event);
  }

  /**
   * Saves the event of a refused or failed attempt in a transaction of its own: the request's
   * transaction, if there is one, is about to roll back with the failure.
   */
  @Transactional(propagation = Propagation.REQUIRES_NEW)
  public void saveInNewTransaction(final AuditEvent event) {
    this.auditEventRepository.save(event);
  }

  /**
   * Deletes one batch of the events created before {@code cutoff}, oldest first, skipping rows
   * another instance has locked, and returns how many it deleted.
   */
  @Transactional
  public int purgeBatch(final Instant cutoff, final int batchSize) {

    final var ids = this.auditEventRepository.lockExpiredIds(cutoff, batchSize);

    if (!ids.isEmpty()) {
      this.auditEventRepository.deleteAllByIdInBatch(ids);
    }

    return ids.size();
  }
}
