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
package io.repsy.os.server.protocols.shared.retention.entities;

import io.repsy.core.uuidv7.UuidV7;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.jspecify.annotations.Nullable;

/** One run of a retention policy (RPS-2802). */
@Entity
@Table(name = "retention_run")
@Getter
@Setter
@NoArgsConstructor
public class RetentionRun {

  @Id
  @UuidV7
  @Column(name = "id", columnDefinition = "uuid", nullable = false)
  private UUID id;

  @Column(name = "repo_id", columnDefinition = "uuid", nullable = false, updatable = false)
  private UUID repoId;

  @Column(name = "manual", nullable = false)
  private boolean manual;

  @Enumerated(EnumType.STRING)
  @Column(name = "status", nullable = false, length = 16)
  private RetentionRunStatus status = RetentionRunStatus.RUNNING;

  @Column(name = "deleted_versions", nullable = false)
  private int deletedVersions;

  @Column(name = "failed_versions", nullable = false)
  private int failedVersions;

  @Column(name = "freed_bytes", nullable = false)
  private long freedBytes;

  @Column(name = "error_message", length = 1024)
  private @Nullable String errorMessage;

  @Column(name = "started_at", nullable = false)
  private Instant startedAt;

  @Column(name = "finished_at")
  private @Nullable Instant finishedAt;
}
