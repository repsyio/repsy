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
import io.repsy.os.shared.user.entities.GrantSource;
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

/** A member of a team (RPS-2877). */
@Entity
@Table(name = "team_member")
@Getter
@Setter
@NoArgsConstructor
public class TeamMember {

  @Id
  @UuidV7
  @Column(name = "id", columnDefinition = "uuid", nullable = false)
  private UUID id;

  @Column(name = "team_id", columnDefinition = "uuid", nullable = false, updatable = false)
  private UUID teamId;

  @Column(name = "user_id", columnDefinition = "uuid", nullable = false, updatable = false)
  private UUID userId;

  /** Whether an ADMIN added the member or an SSO access rule did at a sign-in (RPS-2934). */
  @Enumerated(EnumType.STRING)
  @Column(name = "source", nullable = false, length = 8)
  private GrantSource source = GrantSource.MANUAL;

  /** The access rule that made an SSO membership; null for a manual one or a deleted rule. */
  @Column(name = "sso_rule_id", columnDefinition = "uuid")
  private @Nullable UUID ssoRuleId;

  @CreationTimestamp
  @Column(name = "created_at", nullable = false, updatable = false)
  private Instant createdAt;
}
