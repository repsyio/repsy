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
 * The master key the storage encryption was set up with (RPS-2951), never the key itself: its id,
 * and a random value wrapped by it that only the right key unwraps, so a wrong key is refused at
 * startup, before any object is read with it.
 */
@Entity
@Table(name = "storage_master_key")
@Data
@NoArgsConstructor
public class StorageMasterKey {

  /** The master key was set with {@code STORAGE_ENCRYPT_KEY} or a key file the operator wrote. */
  public static final String SOURCE_ENVIRONMENT = "ENVIRONMENT";

  /** The master key was generated in the panel at the first setup. */
  public static final String SOURCE_PANEL = "PANEL";

  @Id
  @UuidV7
  @Column(name = "id", columnDefinition = "uuid", nullable = false)
  private UUID id;

  @Column(name = "key_id", nullable = false, length = 64)
  private String keyId;

  @Column(name = "check_value", nullable = false, length = 255)
  @ToString.Exclude
  private String checkValue;

  @Column(name = "source", nullable = false, length = 16)
  private String source;

  @CreationTimestamp
  @Column(name = "created_at", nullable = false)
  private Instant createdAt;

  /** When an ADMIN confirmed the recovery file; null until then for a key the panel generated. */
  @Column(name = "recovery_confirmed_at")
  private @Nullable Instant recoveryConfirmedAt;

  /** When a rotation retired the key (RPS-2952); null while it is the current one. */
  @Column(name = "retired_at")
  private @Nullable Instant retiredAt;
}
