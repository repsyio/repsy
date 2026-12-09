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
package io.repsy.os.shared.audit.entities;

import io.repsy.core.uuidv7.UuidV7;
import io.repsy.os.shared.audit.dtos.AuditActorType;
import io.repsy.os.shared.audit.dtos.AuditChannel;
import io.repsy.os.shared.audit.dtos.AuditOutcome;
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
import org.jspecify.annotations.Nullable;

/**
 * One recorded action of the audit log (RPS-2846, V0056). Rows are inserted and, past the
 * retention, deleted; nothing updates one. Names are snapshots, so there is no foreign key.
 */
@Getter
@Setter
@Entity
@Table(name = "audit_event")
@NoArgsConstructor
// The id is assigned on persist; every other non-null field is set by AuditEventService before the
// row is saved.
@SuppressWarnings("NullAway.Init")
public class AuditEvent {

  @Id
  @UuidV7
  @Column(name = "id", columnDefinition = "uuid", nullable = false)
  private UUID id;

  @Column(name = "created_at", nullable = false)
  private Instant createdAt;

  @Enumerated(EnumType.STRING)
  @Column(name = "actor_type", nullable = false, length = 16)
  private AuditActorType actorType;

  @Column(name = "actor_id", columnDefinition = "uuid")
  private @Nullable UUID actorId;

  @Column(name = "actor_name", nullable = false, length = 255)
  private String actorName;

  @Column(name = "credential_name", length = 255)
  private @Nullable String credentialName;

  @Enumerated(EnumType.STRING)
  @Column(name = "channel", nullable = false, length = 16)
  private AuditChannel channel;

  @Column(name = "source_ip", length = 64)
  private @Nullable String sourceIp;

  @Column(name = "user_agent", length = 200)
  private @Nullable String userAgent;

  @Column(name = "action", nullable = false, length = 64)
  private String action;

  @Column(name = "target_type", nullable = false, length = 32)
  private String targetType;

  @Column(name = "target_name", nullable = false, length = 512)
  private String targetName;

  @Column(name = "repo_id", columnDefinition = "uuid")
  private @Nullable UUID repoId;

  @Column(name = "repo_name", length = 255)
  private @Nullable String repoName;

  @Enumerated(EnumType.STRING)
  @Column(name = "outcome", nullable = false, length = 16)
  private AuditOutcome outcome;

  @Column(name = "details", columnDefinition = "text")
  private @Nullable String details;
}
