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
package io.repsy.libs.sso.oidc;

import com.nimbusds.openid.connect.sdk.claims.IDTokenClaimsSet;
import io.repsy.libs.sso.SsoClaims;
import io.repsy.libs.sso.SsoFailure;
import io.repsy.libs.sso.SsoProtocolException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import org.jspecify.annotations.Nullable;

/** Reads the person out of a validated ID token. */
public final class OidcClaimsUtils {

  private static final String EMAIL = "email";
  private static final String EMAIL_VERIFIED = "email_verified";
  private static final String NAME = "name";
  private static final String PREFERRED_USERNAME = "preferred_username";

  private OidcClaimsUtils() {}

  /**
   * The subject, the address, the groups and the preferred username. An address the IdP says it did
   * not verify ({@code email_verified} false) is refused; one it says nothing about is taken, as
   * most IdPs only send the claim for addresses they did not issue.
   */
  public static SsoClaims toClaims(
      final IDTokenClaimsSet claims, final @Nullable String groupsClaim) {

    final var email = claims.getStringClaim(EMAIL);

    if (email == null || email.isBlank() || email.indexOf('@') < 1) {
      throw new SsoProtocolException(SsoFailure.EMAIL_NOT_VERIFIED, "no email claim");
    }

    if (Boolean.FALSE.equals(claims.getBooleanClaim(EMAIL_VERIFIED))) {
      throw new SsoProtocolException(SsoFailure.EMAIL_NOT_VERIFIED, "email_verified false");
    }

    return new SsoClaims(
        claims.getSubject().getValue(),
        email.strip().toLowerCase(Locale.ROOT),
        claims.getStringClaim(NAME),
        groups(claims, groupsClaim),
        claims.getStringClaim(PREFERRED_USERNAME));
  }

  private static List<String> groups(
      final IDTokenClaimsSet claims, final @Nullable String groupsClaim) {

    if (groupsClaim == null || groupsClaim.isBlank()) {
      return List.of();
    }

    final var value = claims.getClaim(groupsClaim);

    if (value instanceof Collection<?> values) {
      final var groups = new ArrayList<String>();
      values.forEach(group -> groups.add(String.valueOf(group)));
      return List.copyOf(groups);
    }

    return value instanceof String group ? List.of(group) : List.of();
  }
}
