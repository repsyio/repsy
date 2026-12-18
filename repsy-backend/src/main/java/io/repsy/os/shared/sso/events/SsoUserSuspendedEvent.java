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
package io.repsy.os.shared.sso.events;

import java.util.UUID;

/**
 * A user that the SSO connection manages was suspended (RPS-2933). Published inside the transaction
 * of the suspension, so a listener that takes away what SSO gave (the team memberships and the
 * ADMIN role the access rules of RPS-2934 make) commits or rolls back with it.
 */
public record SsoUserSuspendedEvent(UUID userId) {}
