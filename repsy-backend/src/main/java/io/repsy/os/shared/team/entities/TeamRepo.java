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
import io.repsy.os.shared.repo.entities.Repo;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.hibernate.annotations.CreationTimestamp;

/**
 * A team's grant on a repository (RPS-2877), stored as three flags from the {@link TeamPermission}
 * it was given with, as Repsy Cloud stores it.
 */
@Entity
@Table(name = "team_repo")
@Getter
@Setter
@NoArgsConstructor
public class TeamRepo {

  @Id
  @UuidV7
  @Column(name = "id", columnDefinition = "uuid", nullable = false)
  private UUID id;

  @Column(name = "team_id", columnDefinition = "uuid", nullable = false, updatable = false)
  private UUID teamId;

  @Column(name = "repo_id", columnDefinition = "uuid", nullable = false, updatable = false)
  private UUID repoId;

  /** The repository, read only: {@link #repoId} writes the column. */
  @ManyToOne(fetch = FetchType.LAZY)
  @JoinColumn(name = "repo_id", nullable = false, insertable = false, updatable = false)
  private Repo repo;

  @Column(name = "can_read", nullable = false)
  private boolean canRead;

  @Column(name = "can_write", nullable = false)
  private boolean canWrite;

  @Column(name = "can_manage", nullable = false)
  private boolean canManage;

  @CreationTimestamp
  @Column(name = "created_at", nullable = false, updatable = false)
  private Instant createdAt;

  /** Sets the three flags of {@code permission}: a higher level carries the lower ones. */
  public void setPermission(final TeamPermission permission) {
    this.canRead = true;
    this.canWrite = permission != TeamPermission.READ;
    this.canManage = permission == TeamPermission.MANAGE;
  }

  /** The level the flags stand for. */
  public TeamPermission getPermission() {
    if (this.canManage) {
      return TeamPermission.MANAGE;
    }

    return this.canWrite ? TeamPermission.WRITE : TeamPermission.READ;
  }
}
