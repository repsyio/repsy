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
package io.repsy.os.shared.audit.repositories;

import io.repsy.os.shared.audit.entities.AuditEvent;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface AuditEventRepository
    extends JpaRepository<AuditEvent, UUID>, JpaSpecificationExecutor<AuditEvent> {

  /**
   * Locks and returns up to {@code limit} of the oldest events created before {@code cutoff}. Rows
   * another instance has locked are skipped ({@code SKIP LOCKED}), so two instances that purge at
   * once never wait for each other nor delete a row twice. PostgreSQL and H2 both take this form.
   */
  @Query(
      value =
          """
          select "id" from "audit_event"
          where "created_at" < :cutoff
          order by "created_at", "id"
          fetch first :limit rows only
          for update skip locked
          """,
      nativeQuery = true)
  List<UUID> lockExpiredIds(@Param("cutoff") Instant cutoff, @Param("limit") int limit);
}
