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
package io.repsy.libs.sso;

import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * What a validated ID token or SAML assertion says about the person, the same for both protocols.
 *
 * @param subject the IdP's stable id of the person ({@code sub}, or the SAML {@code NameID})
 * @param email the address, trimmed and lower case
 * @param name the display name, if the IdP sent one
 * @param groups the values of the connection's groups claim or attribute
 * @param preferredUsername the OIDC {@code preferred_username}, if the IdP sent one; a product may
 *     derive a username from it, never find an existing account by it
 */
public record SsoClaims(
    String subject,
    String email,
    @Nullable String name,
    List<String> groups,
    @Nullable String preferredUsername) {

  /** The claims of a protocol without a preferred username (SAML). */
  public SsoClaims(
      final String subject,
      final String email,
      final @Nullable String name,
      final List<String> groups) {
    this(subject, email, name, groups, null);
  }
}
