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
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.util.UUID;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.jspecify.annotations.Nullable;

/**
 * A component of a stored SBOM, kept so a component can be found across repos (RPS-2818, V0054).
 * The rows are written with their SBOM and go with it.
 */
@Getter
@Setter
@Entity
@Table(name = "sbom_component")
@NoArgsConstructor
// The id is assigned on persist; every reader sees a saved row.
@SuppressWarnings("NullAway.Init")
public class ArtifactSbomComponent {

  @Id
  @UuidV7
  @Column(name = "id", columnDefinition = "uuid", nullable = false)
  private UUID id;

  @Column(name = "sbom_id", columnDefinition = "uuid", nullable = false)
  private UUID sbomId;

  @Column(name = "name", nullable = false, length = 512)
  private String name;

  /** The lower case name, which the search matches by prefix. */
  @Column(name = "name_key", nullable = false, length = 512)
  private String nameKey;

  @Column(name = "version", length = 255)
  private @Nullable String version;

  @Column(name = "purl", length = 1024)
  private @Nullable String purl;

  /** The lower case purl, which the search matches by prefix. */
  @Column(name = "purl_key", length = 1024)
  private @Nullable String purlKey;

  @Column(name = "type", length = 64)
  private @Nullable String type;
}
