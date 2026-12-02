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

import io.repsy.os.shared.repo.entities.Repo;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.MapsId;
import jakarta.persistence.OneToOne;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import lombok.ToString;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.OnDelete;
import org.hibernate.annotations.OnDeleteAction;
import org.hibernate.annotations.UpdateTimestamp;
import org.jspecify.annotations.Nullable;

/** The retention policy of a repo (RPS-2799): one row per repo, created disabled. */
@Entity
@Table(name = "retention_policy")
@Getter
@Setter
@NoArgsConstructor
@ToString(exclude = "repo")
public class RetentionPolicy {

  @Id
  @Column(name = "repo_id", columnDefinition = "uuid", nullable = false, updatable = false)
  private UUID id;

  @OnDelete(action = OnDeleteAction.CASCADE)
  @OneToOne(fetch = FetchType.LAZY)
  @MapsId
  @JoinColumn(name = "repo_id", nullable = false)
  private Repo repo;

  @Column(name = "enabled", nullable = false)
  private boolean enabled;

  @Enumerated(EnumType.STRING)
  @Column(name = "cadence", nullable = false, length = 16)
  private RetentionCadence cadence = RetentionCadence.WEEKLY;

  @Column(name = "package_regex", columnDefinition = "text", nullable = false)
  private String packageRegex = ".*";

  @Column(name = "keep_version_regex", columnDefinition = "text")
  private @Nullable String keepVersionRegex;

  @Column(name = "keep_last_n", nullable = false)
  private int keepLastN;

  @Column(name = "keep_days", nullable = false)
  private int keepDays;

  @Column(name = "prerelease_only", nullable = false)
  private boolean prereleaseOnly;

  /** Set by {@code actions/run}: the next run is recorded as manual. */
  @Column(name = "run_requested", nullable = false)
  private boolean runRequested;

  @Column(name = "last_run_at")
  private @Nullable Instant lastRunAt;

  @Column(name = "next_run_at")
  private @Nullable Instant nextRunAt;

  @CreationTimestamp
  @Column(name = "created_at", nullable = false, updatable = false)
  private Instant createdAt;

  @UpdateTimestamp
  @Column(name = "updated_at", nullable = false)
  private Instant updatedAt;
}
