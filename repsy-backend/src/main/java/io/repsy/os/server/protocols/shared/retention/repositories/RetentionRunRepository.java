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

import io.repsy.os.server.protocols.shared.retention.entities.RetentionRun;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

@Repository
public interface RetentionRunRepository extends JpaRepository<RetentionRun, UUID> {

  Page<RetentionRun> findAllByRepoId(UUID repoId, Pageable pageable);

  Optional<RetentionRun> findByIdAndRepoId(UUID id, UUID repoId);

  /** Deletes the runs started before the cutoff; their versions go with the FK cascade. */
  @Modifying
  @Query("delete from RetentionRun r where r.startedAt < :cutoff")
  int deleteAllStartedBefore(@Param("cutoff") Instant cutoff);
}
