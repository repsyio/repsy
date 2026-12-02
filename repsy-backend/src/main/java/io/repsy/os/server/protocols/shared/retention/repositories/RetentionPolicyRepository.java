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
package io.repsy.os.server.protocols.shared.retention.repositories;

import io.repsy.os.server.protocols.shared.retention.entities.RetentionPolicy;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

@Repository
public interface RetentionPolicyRepository extends JpaRepository<RetentionPolicy, UUID> {

  @Query(
      "select p from RetentionPolicy p where p.enabled = true and p.nextRunAt <= :now"
          + " order by p.nextRunAt")
  List<RetentionPolicy> findDue(@Param("now") Instant now, Limit limit);

  /**
   * Takes a due policy for one run: moves its window on and clears the run request, but only while
   * it is still the window that was read, so two passes never run the same policy.
   *
   * @return 1 when this caller took the policy, 0 when another one did
   */
  @Modifying(clearAutomatically = true, flushAutomatically = true)
  @Query(
      "update RetentionPolicy p set p.lastRunAt = :now, p.nextRunAt = :next,"
          + " p.runRequested = false"
          + " where p.id = :repoId and p.enabled = true and p.nextRunAt = :expected")
  int claim(
      @Param("repoId") UUID repoId,
      @Param("expected") Instant expected,
      @Param("now") Instant now,
      @Param("next") Instant next);
}
