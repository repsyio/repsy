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
package io.repsy.os;

import io.repsy.libs.testsupport.AbstractCommittedRowsGuard;
import io.repsy.protocols.shared.repo.dtos.RepoType;
import java.util.Set;

/**
 * The OS side of {@link AbstractCommittedRowsGuard}: the startup seeding creates one default repo
 * per {@link RepoType}. Registered on {@link AbstractIT}.
 */
public final class CommittedRowsGuard extends AbstractCommittedRowsGuard {

  @Override
  protected int defaultRepoCount() {
    return RepoType.values().length;
  }

  /**
   * The audit log is append-only, and a refused sign-in is recorded in a transaction of its own
   * that a test's rollback does not undo (RPS-2846). {@code AuditEventIT} deletes its own rows.
   * With the storage encryption on, the first write of a repository commits its data key in a
   * transaction of its own (RPS-2950), whatever the test's transaction does afterwards. The master
   * key of a context with the encryption on is recorded once, at its startup (RPS-2951).
   */
  @Override
  protected Set<String> ignoredTables() {
    return Set.of("audit_event", "repo_storage_key", "storage_master_key");
  }
}
