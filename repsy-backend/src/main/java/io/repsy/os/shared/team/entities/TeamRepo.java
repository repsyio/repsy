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
import jakarta.persistence.Id;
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
    return permissionOf(this.canWrite, this.canManage);
  }

  /** The level two flags stand for: managing carries writing, and every grant reads. */
  public static TeamPermission permissionOf(final boolean canWrite, final boolean canManage) {
    if (canManage) {
      return TeamPermission.MANAGE;
    }

    return canWrite ? TeamPermission.WRITE : TeamPermission.READ;
  }
}
