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

import java.time.Duration;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;

/** The limits of the SSO connection of the instance (RPS-2930) and of its sign-in (RPS-2931). */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class SsoConstants {

  /** At most this many allowed e-mail domains. */
  public static final int MAX_ALLOWED_DOMAINS = 50;

  /** The longest domain name (RFC 1035). */
  public static final int MAX_DOMAIN_LENGTH = 253;

  /** The prefix of the {@code state} of a started sign-in. */
  public static final String STATE_PREFIX = "rss-";

  /** The prefix of the hand-off code the panel exchanges for tokens. */
  public static final String HANDOFF_PREFIX = "rsc-";

  /** The prefix of the token of a link request. */
  public static final String LINK_PREFIX = "rsl-";

  /** How long a started sign-in waits for the IdP. */
  public static final Duration REQUEST_TTL = Duration.ofMinutes(10);

  /** How long the panel has to exchange a hand-off code. */
  public static final Duration HANDOFF_TTL = Duration.ofSeconds(60);

  /** How long a link request waits for the password sign-in. */
  public static final Duration LINK_TTL = Duration.ofMinutes(10);

  /** The audit {@code method} of an OIDC sign-in. */
  public static final String METHOD_OIDC = "oidc";

  /** The audit {@code method} of a SAML sign-in. */
  public static final String METHOD_SAML = "saml";

  /** The route of the SP metadata, which is also the SP entity id (RPS-2932). */
  public static final String SAML_METADATA_PATH = "/api/auth/sso/saml/metadata";

  /** The route of the assertion consumer service (HTTP-POST binding). */
  public static final String SAML_ACS_PATH = "/api/auth/sso/saml/acs";

  /** The audit target name of the connection of the instance. */
  public static final String AUDIT_TARGET = "sso";
}
