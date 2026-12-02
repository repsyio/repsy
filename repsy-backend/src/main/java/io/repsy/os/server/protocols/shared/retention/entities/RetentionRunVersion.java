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
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/** A version a retention run deleted (RPS-2802). */
@Entity
@Table(name = "retention_run_version")
@Getter
@Setter
@NoArgsConstructor
public class RetentionRunVersion {

  @Id
  @UuidV7
  @Column(name = "id", columnDefinition = "uuid", nullable = false)
  private UUID id;

  @Column(name = "run_id", columnDefinition = "uuid", nullable = false, updatable = false)
  private UUID runId;

  @Column(name = "package_name", nullable = false, length = 512)
  private String packageName;

  @Column(name = "version", nullable = false, length = 255)
  private String version;

  @Column(name = "freed_bytes", nullable = false)
  private long freedBytes;

  @Column(name = "deleted_at", nullable = false)
  private Instant deletedAt;
}
