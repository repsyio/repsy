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
package io.repsy.os.shared.storage.entities;

import io.repsy.core.uuidv7.UuidV7;
import io.repsy.protocols.shared.repo.dtos.RepoType;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.jspecify.annotations.Nullable;

/**
 * The progress of one part of a {@link StorageMigration} (RPS-2970): a repository, or the trash of
 * a repository type. {@link #lastPath} is the cursor, the path of the last object handled in path
 * order, so an interrupted run goes on after it.
 */
@Entity
@Table(name = "storage_migration_progress")
@Data
@NoArgsConstructor
public class StorageMigrationProgress {

  /** What a part copies. */
  public enum Scope {
    /** The objects of a repository: its directory and its SBOM files. */
    REPO,
    /** The trash of a repository type, on the first run. */
    TRASH
  }

  /** Where a part stands. */
  public enum State {
    PENDING,
    RUNNING,
    DONE,
    /** Done, but some objects could not be copied or verified. */
    FAILED
  }

  @Id
  @UuidV7
  @Column(name = "id", columnDefinition = "uuid", nullable = false)
  private UUID id;

  @Column(name = "migration_id", columnDefinition = "uuid", nullable = false)
  private UUID migrationId;

  @Enumerated(EnumType.STRING)
  @Column(name = "scope", nullable = false, length = 8)
  private Scope scope;

  @Enumerated(EnumType.STRING)
  @Column(name = "repo_type", nullable = false, length = 16)
  private RepoType repoType;

  @Column(name = "repo_id", columnDefinition = "uuid")
  private @Nullable UUID repoId;

  @Column(name = "repo_name", length = 25)
  private @Nullable String repoName;

  @Enumerated(EnumType.STRING)
  @Column(name = "state", nullable = false, length = 16)
  private State state;

  @Column(name = "last_path", columnDefinition = "text")
  private @Nullable String lastPath;

  @Column(name = "copied_objects", nullable = false)
  private long copiedObjects;

  @Column(name = "copied_bytes", nullable = false)
  private long copiedBytes;

  @Column(name = "unchanged_objects", nullable = false)
  private long unchangedObjects;

  @Column(name = "deleted_objects", nullable = false)
  private long deletedObjects;

  @Column(name = "skipped_objects", nullable = false)
  private long skippedObjects;

  @Column(name = "failed_objects", nullable = false)
  private long failedObjects;

  @Column(name = "error", length = 512)
  private @Nullable String error;

  @Column(name = "started_at")
  private @Nullable Instant startedAt;

  @Column(name = "finished_at")
  private @Nullable Instant finishedAt;
}
