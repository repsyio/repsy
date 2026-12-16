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
package io.repsy.os.shared.team.entities;

import io.repsy.core.uuidv7.UuidV7;
import io.repsy.os.generated.model.TeamPermission;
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
 * A team of the instance (RPS-2877): users that share grants on repositories. The OS counterpart of
 * Repsy Cloud's {@code OrgTeam}, without the organization.
 */
@Entity
@Table(name = "team")
@Getter
@Setter
@NoArgsConstructor
public class Team {

  @Id
  @UuidV7
  @Column(name = "id", columnDefinition = "uuid", nullable = false)
  private UUID id;

  @Column(name = "name", length = 100, nullable = false)
  private String name;

  /** The team's name in the API, unique in the instance. */
  @Column(name = "slug", length = 100, nullable = false)
  private String slug;

  @Column(name = "description", length = 300)
  private @Nullable String description;

  /**
   * The team's permission on every repository, those created later included (RPS-2916); null when
   * it has none.
   */
  @Enumerated(EnumType.STRING)
  @Column(name = "all_repos_permission", length = 16)
  private @Nullable TeamPermission allReposPermission;

  @CreationTimestamp
  @Column(name = "created_at", nullable = false, updatable = false)
  private Instant createdAt;
}
