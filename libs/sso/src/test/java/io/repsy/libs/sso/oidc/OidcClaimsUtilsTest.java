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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.oauth2.sdk.ParseException;
import com.nimbusds.openid.connect.sdk.claims.IDTokenClaimsSet;
import io.repsy.libs.sso.SsoFailure;
import io.repsy.libs.sso.SsoProtocolException;
import java.util.Date;
import java.util.List;
import java.util.function.UnaryOperator;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** The claims a sign-in takes from an ID token. */
class OidcClaimsUtilsTest {

  private static IDTokenClaimsSet idToken(final UnaryOperator<JWTClaimsSet.Builder> change)
      throws ParseException {
    final var builder =
        new JWTClaimsSet.Builder()
            .issuer("https://idp.example.test")
            .subject("subject-1")
            .audience("repsy")
            .issueTime(new Date())
            .expirationTime(new Date(System.currentTimeMillis() + 60_000))
            .claim("email", " Ada@Example.TEST ")
            .claim("name", "Ada");
    return new IDTokenClaimsSet(change.apply(builder).build());
  }

  @Test
  @DisplayName("The address is trimmed and lower-cased, and the groups claim is read")
  void readsTheClaims() throws ParseException {
    final var claims =
        OidcClaimsUtils.toClaims(idToken(b -> b.claim("groups", List.of("dev", "ops"))), "groups");

    assertThat(claims.subject()).isEqualTo("subject-1");
    assertThat(claims.email()).isEqualTo("ada@example.test");
    assertThat(claims.name()).isEqualTo("Ada");
    assertThat(claims.groups()).containsExactly("dev", "ops");
    assertThat(claims.preferredUsername()).isNull();
  }

  @Test
  @DisplayName("The preferred username is read when the IdP sends it")
  void readsThePreferredUsername() throws ParseException {
    final var claims =
        OidcClaimsUtils.toClaims(idToken(b -> b.claim("preferred_username", "ada.l")), null);

    assertThat(claims.preferredUsername()).isEqualTo("ada.l");
  }

  @Test
  @DisplayName("A single group is a list of one, and no groups claim is no groups")
  void readsOneOrNoGroup() throws ParseException {
    final var one = idToken(b -> b.claim("groups", "dev"));
    final var number = idToken(b -> b.claim("groups", 7));

    assertThat(OidcClaimsUtils.toClaims(one, "groups").groups()).containsExactly("dev");
    assertThat(OidcClaimsUtils.toClaims(one, null).groups()).isEmpty();
    assertThat(OidcClaimsUtils.toClaims(one, " ").groups()).isEmpty();
    assertThat(OidcClaimsUtils.toClaims(number, "groups").groups()).isEmpty();
  }

  @Test
  @DisplayName("A token without a usable address is refused")
  void missingEmailIsRefused() throws ParseException {
    for (final var email : new String[] {null, " ", "@example.test"}) {
      final var claims = idToken(b -> b.claim("email", email));

      assertThatThrownBy(() -> OidcClaimsUtils.toClaims(claims, null))
          .isInstanceOfSatisfying(
              SsoProtocolException.class,
              e -> assertThat(e.failure()).isEqualTo(SsoFailure.EMAIL_NOT_VERIFIED));
    }
  }

  @Test
  @DisplayName("An address the IdP did not verify is refused, one it calls verified is taken")
  void unverifiedEmailIsRefused() throws ParseException {
    final var unverified = idToken(b -> b.claim("email_verified", false));
    final var verified = idToken(b -> b.claim("email_verified", true));

    assertThatThrownBy(() -> OidcClaimsUtils.toClaims(unverified, null))
        .isInstanceOf(SsoProtocolException.class)
        .hasMessage("EMAIL_NOT_VERIFIED: email_verified false");
    assertThat(OidcClaimsUtils.toClaims(verified, null).email()).isEqualTo("ada@example.test");
  }
}
