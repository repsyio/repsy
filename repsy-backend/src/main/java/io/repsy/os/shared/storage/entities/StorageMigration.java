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
 * One run of the migration of the installation to encrypted storage (RPS-2970): it copies the
 * objects of every repository to the target backend. Its progress is kept per repository ({@link
 * StorageMigrationProgress}); a run in {@link State#RUNNING} is taken up again at startup.
 */
@Entity
@Table(name = "storage_migration")
@Data
@NoArgsConstructor
public class StorageMigration {

  /** What a run copies. */
  public enum Mode {
    /** Every object and the trash: the first run. */
    FULL,
    /**
     * What is new or changed since {@code since}; the target loses what the source no longer has.
     */
    SYNC
  }

  /** Where a run stands. */
  public enum State {
    RUNNING,
    /** An ADMIN stopped it; it goes on only when started again. */
    STOPPED,
    /** Every object copied and verified. */
    COMPLETED,
    /** Done, but some objects could not be copied or verified: run it again. */
    FAILED
  }

  @Id
  @UuidV7
  @Column(name = "id", columnDefinition = "uuid", nullable = false)
  private UUID id;

  @Column(name = "target", nullable = false, length = 32)
  private String target;

  @Enumerated(EnumType.STRING)
  @Column(name = "mode", nullable = false, length = 8)
  private Mode mode;

  @Enumerated(EnumType.STRING)
  @Column(name = "state", nullable = false, length = 16)
  private State state;

  /** A {@link Mode#SYNC} run copies the objects written after this again. */
  @Column(name = "since")
  private @Nullable Instant since;

  @Column(name = "started_at", nullable = false)
  private Instant startedAt;

  @Column(name = "finished_at")
  private @Nullable Instant finishedAt;
}
