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
package io.repsy.os.shared.user.utils;

import io.repsy.os.shared.user.dtos.UserInfo;
import io.repsy.os.shared.user.entities.User;
import io.repsy.os.shared.user.entities.UserRole;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * Which users the SSO connection manages (RPS-2933): a user that SSO made or linked ({@code
 * sso_connection_id} set), except an ADMIN with a password. That ADMIN is the break-glass of SSO
 * decision 7 and is never managed or blocked, whatever its row says.
 */
public final class UserSsoUtils {

  private UserSsoUtils() {}

  public static boolean isManaged(final User user) {
    return isManaged(user.getSsoConnectionId(), user.getRole(), user.getHash());
  }

  public static boolean isManaged(final UserInfo user) {
    return isManaged(user.getSsoConnectionId(), user.getRole(), user.getHash());
  }

  /** Whether the user is an ADMIN with a password, the break-glass of SSO decision 7. */
  public static boolean isLocalAdmin(final User user) {
    return user.getRole() == UserRole.ADMIN && user.getHash() != null;
  }

  static boolean isManaged(
      final @Nullable UUID ssoConnectionId, final UserRole role, final @Nullable String hash) {
    return ssoConnectionId != null && !(role == UserRole.ADMIN && hash != null);
  }
}
