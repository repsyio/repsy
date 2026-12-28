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
package io.repsy.os.server.protocols.shared.proxy.entities;

import io.repsy.core.uuidv7.UuidV7;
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
import lombok.Data;
import lombok.EqualsAndHashCode;
import lombok.NoArgsConstructor;
import lombok.ToString;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.OnDelete;
import org.hibernate.annotations.OnDeleteAction;
import org.jspecify.annotations.Nullable;

/** An upstream of a proxy repository; the lowest priority is asked first. */
@Data
@Entity
@Table(name = "proxy")
@NoArgsConstructor
@ToString(exclude = {"repo", "password"})
@EqualsAndHashCode(exclude = {"repo"})
public class Proxy {

  @Id
  @UuidV7
  @Column(name = "id", columnDefinition = "uuid", nullable = false)
  private UUID id;

  @Column(name = "url", nullable = false, length = 2048)
  private String url;

  @Column(name = "active", nullable = false)
  private boolean active;

  @Column(name = "priority", nullable = false)
  private int priority;

  @Column(name = "ssl_validation_disabled", nullable = false)
  private boolean sslValidationDisabled;

  /** Milliseconds. */
  @Column(name = "connection_timeout", nullable = false)
  private int connectionTimeout;

  @Column(name = "private_proxy", nullable = false)
  private boolean privateProxy;

  @Column(name = "username")
  private @Nullable String username;

  /** Encrypted by {@code SecretCipherService} with the key {@code proxy}. */
  @Column(name = "password", length = 2048)
  private @Nullable String password;

  @CreationTimestamp
  @Column(name = "created_at", nullable = false, updatable = false)
  private Instant createdAt;

  @ManyToOne(fetch = FetchType.LAZY)
  @JoinColumn(name = "repo_id", nullable = false)
  @OnDelete(action = OnDeleteAction.CASCADE)
  private Repo repo;
}
