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
package io.repsy.os.shared.sso.constants;

import lombok.AccessLevel;
import lombok.NoArgsConstructor;

/** The limits of the SSO connection of the instance (RPS-2930). */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class SsoConstants {

  /** The route of the connection, which is also its {@code Location}. */
  public static final String CONNECTION_PATH = "/api/sso/connection";

  /** At most this many allowed e-mail domains. */
  public static final int MAX_ALLOWED_DOMAINS = 50;

  /** The longest domain name (RFC 1035). */
  public static final int MAX_DOMAIN_LENGTH = 253;
}
