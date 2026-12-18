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
package io.repsy.os.shared.user.dtos;

import com.fasterxml.jackson.annotation.JsonIgnore;
import io.repsy.os.shared.user.entities.UserRole;
import io.repsy.protocols.shared.auth.StoredPasswordCredentials;
import java.time.Instant;
import java.util.UUID;
import lombok.Builder;
import lombok.Data;
import org.jspecify.annotations.Nullable;

@Data
@Builder
public class UserInfo implements StoredPasswordCredentials {
  @JsonIgnore private UUID id;
  private String username;
  private String hash;
  private String salt;
  private UserRole role;
  private Instant createdAt;
  private Instant lastLoginAt;
  private int tokenVersion;
  private @Nullable UUID ssoConnectionId;
  private @Nullable Instant suspendedAt;
}
