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
package io.repsy.libs.sso.constants;

import java.time.Duration;

/** The fixed limits of the IdP protocols. */
public final class SsoProtocolConstants {

  /** The clock difference allowed between this server and the IdP. */
  public static final Duration CLOCK_SKEW = Duration.ofMinutes(2);

  /** The timeout of every call to an IdP. */
  public static final Duration IDP_TIMEOUT = Duration.ofSeconds(5);

  /** The largest OIDC document (discovery, JWKS, token answer) read from an IdP. */
  public static final int MAX_IDP_RESPONSE_BYTES = 256 * 1024;

  /** How long an IdP's discovery document and its key source are kept. */
  public static final Duration DISCOVERY_TTL = Duration.ofHours(1);

  /** The scopes every OIDC sign-in asks for, before the connection's own. */
  public static final String BASE_SCOPES = "openid email profile";

  /** The largest SAML response or IdP metadata document read. */
  public static final int MAX_SAML_DOCUMENT_BYTES = 1024 * 1024;

  /**
   * The longest base64 {@code SAMLResponse} read: a document of the size above, with line breaks.
   */
  public static final int MAX_SAML_RESPONSE_CHARS = 2 * MAX_SAML_DOCUMENT_BYTES;

  /** The random bytes of the id of a SAML {@code AuthnRequest}. */
  public static final int SAML_REQUEST_ID_BYTES = 20;

  private SsoProtocolConstants() {}
}
