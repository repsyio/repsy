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
package io.repsy.os.shared.sso.entities;

import io.repsy.core.uuidv7.UuidV7;
import io.repsy.os.generated.model.SsoProtocol;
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
import org.hibernate.annotations.UpdateTimestamp;
import org.jspecify.annotations.Nullable;

/**
 * The single sign-on connection of the instance (RPS-2930): at most one row, which the unique and
 * always true {@code singleton} column holds to. The OIDC fields or the SAML fields are set, the
 * other protocol's are null.
 */
@Entity
@Table(name = "sso_connection")
@Getter
@Setter
@NoArgsConstructor
public class SsoConnection {

  @Id
  @UuidV7
  @Column(name = "id", columnDefinition = "uuid", nullable = false)
  private UUID id;

  /** Always true: its unique constraint keeps the instance at one connection. */
  @Column(name = "singleton", nullable = false, updatable = false)
  private boolean singleton = true;

  @Enumerated(EnumType.STRING)
  @Column(name = "protocol", length = 8, nullable = false)
  private SsoProtocol protocol;

  @Column(name = "enabled", nullable = false)
  private boolean enabled;

  @Column(name = "require_sso", nullable = false)
  private boolean requireSso;

  @Column(name = "issuer", length = 512)
  private @Nullable String issuer;

  @Column(name = "client_id", length = 255)
  private @Nullable String clientId;

  /** The OIDC client secret, encrypted ({@code v1:sso:...}); never returned. */
  @Column(name = "client_secret", length = 4096)
  private @Nullable String clientSecret;

  @Column(name = "scopes", length = 255)
  private @Nullable String scopes;

  @Column(name = "groups_claim", length = 128)
  private @Nullable String groupsClaim;

  @Column(name = "idp_entity_id", length = 512)
  private @Nullable String idpEntityId;

  @Column(name = "idp_sso_url", length = 512)
  private @Nullable String idpSsoUrl;

  @Column(name = "idp_certificates", columnDefinition = "text")
  private @Nullable String idpCertificates;

  @Column(name = "idp_metadata_url", length = 512)
  private @Nullable String idpMetadataUrl;

  @Column(name = "groups_attribute", length = 255)
  private @Nullable String groupsAttribute;

  /** The allowed e-mail domains, lower case and comma separated; empty allows every user. */
  @Column(name = "allowed_domains", columnDefinition = "text", nullable = false)
  private String allowedDomains = "";

  @CreationTimestamp
  @Column(name = "created_at", nullable = false, updatable = false)
  private Instant createdAt;

  @UpdateTimestamp
  @Column(name = "updated_at", nullable = false)
  private Instant updatedAt;
}
