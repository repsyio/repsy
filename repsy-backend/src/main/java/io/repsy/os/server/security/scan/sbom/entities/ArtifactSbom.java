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
package io.repsy.os.server.security.scan.sbom.entities;

import io.repsy.core.uuidv7.UuidV7;
import io.repsy.os.server.security.scan.sbom.dtos.SbomSource;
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
import org.hibernate.annotations.CreationTimestamp;
import org.jspecify.annotations.Nullable;

/**
 * The SBOM of a package version (RPS-2814, V0053). The document is a gzip file in the storage of
 * the repo's type under {@link #storageKey}; the row describes it.
 */
@Getter
@Setter
@Entity
@Table(name = "artifact_sbom")
@NoArgsConstructor
// The id is assigned on persist and createdAt by Hibernate; every reader sees a saved row.
@SuppressWarnings("NullAway.Init")
public class ArtifactSbom {

  @Id
  @UuidV7
  @Column(name = "id", columnDefinition = "uuid", nullable = false)
  private UUID id;

  @Column(name = "repo_id", columnDefinition = "uuid", nullable = false)
  private UUID repoId;

  @Column(name = "artifact_name", nullable = false, length = 512)
  private String artifactName;

  @Column(name = "artifact_version", nullable = false, length = 512)
  private String artifactVersion;

  @Column(name = "scan_id", columnDefinition = "uuid")
  private @Nullable UUID scanId;

  @Column(name = "format", nullable = false, length = 32)
  private String format;

  @Column(name = "spec_version", nullable = false, length = 16)
  private String specVersion;

  @Enumerated(EnumType.STRING)
  @Column(name = "source", nullable = false, length = 16)
  private SbomSource source;

  @Column(name = "component_count", nullable = false)
  private int componentCount;

  /**
   * The components of the SBOM in {@code sbom_component} (RPS-2818): fewer than {@link
   * #componentCount} when the SBOM is above the indexing cap, null for an SBOM stored before they
   * were indexed.
   */
  @Column(name = "indexed_component_count")
  private @Nullable Integer indexedComponentCount;

  @Column(name = "size_bytes", nullable = false)
  private long sizeBytes;

  @Column(name = "sha256", nullable = false, length = 64)
  private String sha256;

  @Column(name = "storage_key", nullable = false, length = 1024)
  private String storageKey;

  @CreationTimestamp
  @Column(name = "created_at", nullable = false)
  private Instant createdAt;
}
