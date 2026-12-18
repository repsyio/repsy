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
package io.repsy.os.shared.user.contracts;

import java.util.UUID;

/**
 * Lets the user module ask whether single sign-on holds a user to SSO without depending on the SSO
 * module (RPS-2933): {@code SsoEnforcementService} in {@code shared.sso} implements it.
 */
public interface SsoRequirement {

  /**
   * Whether the connection {@code connectionId} requires SSO of the users it manages now: it is on,
   * it requires SSO and {@code SSO_DISABLED} is not set.
   */
  boolean isRequired(UUID connectionId);
}
