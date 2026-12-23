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
import lombok.ToString;
import org.hibernate.annotations.CreationTimestamp;
import org.jspecify.annotations.Nullable;

/**
 * A data key of the storage encryption of a repository (RPS-2950), wrapped by the master key. The
 * wrapped key is kept out of {@code toString}.
 */
@Entity
@Table(name = "repo_storage_key")
@Data
@NoArgsConstructor
public class RepoStorageKey {
  @Id
  @UuidV7
  @Column(name = "id", columnDefinition = "uuid", nullable = false)
  private UUID id;

  @Column(name = "repo_id", columnDefinition = "uuid", nullable = false)
  private UUID repoId;

  @Column(name = "wrapped_key", nullable = false, length = 255)
  @ToString.Exclude
  private String wrappedKey;

  /** The id of the master key that wrapped the key (RPS-2951); null on a key of RPS-2950. */
  @Column(name = "master_key_id", length = 64)
  private @Nullable String masterKeyId;

  @CreationTimestamp
  @Column(name = "created_at", nullable = false)
  private Instant createdAt;

  /**
   * When the key is deleted, the crypto-shredding of RPS-2952: set when its repository is deleted,
   * to the end of the trash window; null while the repository exists.
   */
  @Column(name = "shred_after")
  private @Nullable Instant shredAfter;
}
