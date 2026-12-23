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
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.jspecify.annotations.Nullable;

/**
 * A rekey of a repository (RPS-2952): its objects move from the names and content of the previous
 * key to those of the new one. The objects still to move are found in the storage, under the names
 * of the previous key, so the row holds no cursor: a rekey in {@value #STATE_RUNNING} is resumed at
 * startup where the storage says it stands.
 */
@Entity
@Table(name = "repo_storage_rekey")
@Data
@NoArgsConstructor
public class RepoStorageRekey {

  /** The objects are being moved; the previous key is still kept. */
  public static final String STATE_RUNNING = "RUNNING";

  /** Every object moved and the previous key deleted. */
  public static final String STATE_DONE = "DONE";

  @Id
  @UuidV7
  @Column(name = "id", columnDefinition = "uuid", nullable = false)
  private UUID id;

  @Column(name = "repo_id", columnDefinition = "uuid", nullable = false)
  private UUID repoId;

  @Column(name = "previous_key_id", columnDefinition = "uuid", nullable = false)
  private UUID previousKeyId;

  @Column(name = "new_key_id", columnDefinition = "uuid", nullable = false)
  private UUID newKeyId;

  @Column(name = "state", nullable = false, length = 16)
  private String state;

  @Column(name = "moved_objects", nullable = false)
  private long movedObjects;

  @Column(name = "started_at", nullable = false)
  private Instant startedAt;

  @Column(name = "finished_at")
  private @Nullable Instant finishedAt;
}
