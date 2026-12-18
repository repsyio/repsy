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
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.jspecify.annotations.Nullable;

/**
 * A started SSO sign-in (RPS-2931): the state and the nonce only as their SHA-256, the PKCE
 * verifier and the redirect URI the IdP was given. It works once and for 10 minutes.
 */
@Entity
@Table(name = "sso_login_request")
@Getter
@Setter
@NoArgsConstructor
public class SsoLoginRequest {

  @Id
  @UuidV7
  @Column(name = "id", columnDefinition = "uuid", nullable = false)
  private UUID id;

  @Column(name = "connection_id", columnDefinition = "uuid", nullable = false)
  private UUID connectionId;

  @Column(name = "state_hash", length = 64, nullable = false)
  private String stateHash;

  @Column(name = "nonce_hash", length = 64, nullable = false)
  private String nonceHash;

  @Column(name = "code_verifier", length = 128, nullable = false)
  private String codeVerifier;

  @Column(name = "redirect_uri", length = 2048, nullable = false)
  private String redirectUri;

  @Column(name = "return_url", length = 2048)
  private @Nullable String returnUrl;

  @Column(name = "expires_at", nullable = false)
  private Instant expiresAt;
}
