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
import com.nimbusds.oauth2.sdk.pkce.CodeVerifier;
import com.nimbusds.openid.connect.sdk.op.OIDCProviderMetadata;
import io.repsy.libs.sso.SsoClaims;
import io.repsy.libs.sso.SsoFailure;
import io.repsy.libs.sso.SsoProtocolException;
import io.repsy.libs.sso.http.ResolvingSsoHttpClient;
import java.io.IOException;
import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.Set;
import java.util.function.UnaryOperator;
import org.apache.hc.client5.http.SystemDefaultDnsResolver;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** The OIDC relying party against an IdP on 127.0.0.1. */
class OidcServiceTest {

  private static final String NONCE = "nonce-1";
  private static final URI REDIRECT = URI.create("https://repsy.example.test/callback");

  private TestOidcIdentityProvider idp;
  private ResolvingSsoHttpClient http;
  private OidcService service;

  @BeforeEach
  void start() {
    this.idp = new TestOidcIdentityProvider();
    this.http =
        new ResolvingSsoHttpClient(
            SystemDefaultDnsResolver.INSTANCE, Duration.ofSeconds(5), "Repsy SSO test");
    this.service = new OidcService(this.http, Set.of("127.0.0.1"));
  }

  @AfterEach
  void stop() throws IOException {
    this.idp.close();
    this.http.close();
  }

  @Test
  @DisplayName("A good ID token signs the person in, with client_secret_basic")
  void signsIn() {
    this.idp.nextIdToken(this.idp.claims("subject-1", "Ada@Example.TEST", NONCE).build());

    final var claims = this.signIn();

    assertThat(claims)
        .isEqualTo(
            new SsoClaims("subject-1", "ada@example.test", "Ada Lovelace", List.of("dev", "ops")));
    assertThat(this.idp.lastAuthorization()).startsWith("Basic ");
    assertThat(this.idp.lastTokenBody()).contains("code_verifier=").contains("code=code-1");
  }

  @Test
  @DisplayName("An IdP that only takes client_secret_post gets the secret in the body")
  void postsTheSecret() {
    this.idp.authMethods("[\"client_secret_post\"]");
    this.idp.nextIdToken(this.idp.claims("subject-1", "ada@example.test", NONCE).build());

    this.signIn();

    assertThat(this.idp.lastAuthorization()).isEqualTo("null");
    assertThat(this.idp.lastTokenBody()).contains("client_secret=secret-1");
  }

  @Test
  @DisplayName("A token whose nonce is not the sign-in's is refused")
  void wrongNonceIsRefused() {
    this.idp.nextIdToken(this.idp.claims("subject-1", "ada@example.test", "other").build());

    expect(this::signIn, SsoFailure.TOKEN_INVALID);
  }

  @Test
  @DisplayName("A token without a nonce is refused")
  void missingNonceIsRefused() {
    this.idp.nextIdToken(
        this.idp.claims("subject-1", "ada@example.test", NONCE).claim("nonce", null).build());

    expect(this::signIn, SsoFailure.TOKEN_INVALID);
  }

  @Test
  @DisplayName("A token of another audience, issuer or authorized party is refused")
  void misaddressedTokensAreRefused() {
    for (final UnaryOperator<JWTClaimsSet.Builder> change :
        List.<UnaryOperator<JWTClaimsSet.Builder>>of(
            b -> b.audience("other-client"),
            b -> b.issuer("https://evil.example.test"),
            b -> b.audience(List.of("repsy", "other")).claim("azp", "other"))) {
      this.idp.nextIdToken(
          change.apply(this.idp.claims("subject-1", "ada@example.test", NONCE)).build());

      expect(this::signIn, SsoFailure.TOKEN_INVALID);
    }
  }

  @Test
  @DisplayName("An expired token and one issued in the future, beyond the skew, are refused")
  void tokensOutsideTheirTimeAreRefused() {
    final var now = Instant.now();

    this.idp.nextIdToken(
        this.idp
            .claims("subject-1", "ada@example.test", NONCE)
            .expirationTime(Date.from(now.minusSeconds(600)))
            .issueTime(Date.from(now.minusSeconds(900)))
            .build());
    expect(this::signIn, SsoFailure.TOKEN_INVALID);

    this.idp.nextIdToken(
        this.idp
            .claims("subject-1", "ada@example.test", NONCE)
            .issueTime(Date.from(now.plusSeconds(600)))
            .expirationTime(Date.from(now.plusSeconds(900)))
            .build());
    expect(this::signIn, SsoFailure.TOKEN_INVALID);
  }

  @Test
  @DisplayName("A token signed with a key the JWKS does not publish is refused")
  void unknownKeyIsRefused() {
    this.idp.nextIdTokenOfUnknownKey(
        this.idp.claims("subject-1", "ada@example.test", NONCE).build());

    expect(this::signIn, SsoFailure.TOKEN_INVALID);
  }

  @Test
  @DisplayName("After a key rollover the JWKS is fetched again for the new key id")
  void newKeyIdRefreshesTheJwks() {
    this.idp.nextIdToken(this.idp.claims("subject-1", "ada@example.test", NONCE).build());
    this.signIn();

    this.idp.rotateKey("k2");
    this.idp.nextIdToken(this.idp.claims("subject-1", "ada@example.test", NONCE).build());

    assertThat(this.signIn().subject()).isEqualTo("subject-1");
  }

  @Test
  @DisplayName("An address the IdP did not verify is refused")
  void unverifiedEmailIsRefused() {
    this.idp.nextIdToken(
        this.idp
            .claims("subject-1", "ada@example.test", NONCE)
            .claim("email_verified", false)
            .build());

    expect(this::signIn, SsoFailure.EMAIL_NOT_VERIFIED);
  }

  @Test
  @DisplayName("An error of the token endpoint is an IdP error")
  void tokenEndpointErrorIsAnIdpError() {
    this.idp.tokenAnswer(400, "{\"error\":\"invalid_grant\"}");
    expect(this::signIn, SsoFailure.IDP_ERROR);

    this.idp.tokenAnswer(200, "not json");
    expect(this::signIn, SsoFailure.IDP_ERROR);
  }

  @Test
  @DisplayName("A symmetric algorithm in the discovery document still means RS256")
  void symmetricAlgorithmsAreIgnored() {
    this.idp.signingAlgorithms("[\"HS256\"]");
    this.idp.nextIdToken(this.idp.claims("subject-1", "ada@example.test", NONCE).build());

    assertThat(this.signIn().subject()).isEqualTo("subject-1");
  }

  @Test
  @DisplayName("The discovery document is fetched once and must name the issuer")
  void discoveryIsCachedAndChecked() {
    final var first = this.service.discover(this.idp.issuer());
    final var second = this.service.discover(this.idp.issuer());

    assertThat(second).isSameAs(first);
    assertThat(this.idp.discoveryCalls()).isEqualTo(1);

    this.idp.discoveryIssuer("https://evil.example.test");
    expect(() -> this.service.discover(this.idp.issuer() + "/"), SsoFailure.IDP_ERROR);
  }

  @Test
  @DisplayName("An issuer that is not https, unreachable or not an IdP is an IdP error")
  void unusableIssuersAreRefused() {
    final var plainHttp = new OidcService(this.http, Set.of());

    expect(() -> plainHttp.discover(this.idp.issuer()), SsoFailure.IDP_ERROR);
    expect(() -> this.service.discover("http://127.0.0.1:1"), SsoFailure.IDP_ERROR);
    expect(() -> this.service.discover(this.idp.issuer() + "/token"), SsoFailure.IDP_ERROR);
    expect(() -> this.service.checked(null), SsoFailure.IDP_ERROR);
    expect(() -> this.service.checked(URI.create("mailto:a@b")), SsoFailure.IDP_ERROR);
  }

  @Test
  @DisplayName("The authorization URL carries the state, the nonce, PKCE S256 and the scopes")
  void authorizationUri() {
    final var metadata = this.service.discover(this.idp.issuer());
    final var verifier = new CodeVerifier();

    final var uri =
        this.service.authorizationUri(
            metadata, this.idp.connection("groups"), REDIRECT, "state-1", NONCE, verifier);

    assertThat(uri.toString())
        .startsWith(this.idp.issuer() + "/authorize?")
        .contains("state=state-1", "nonce=nonce-1", "code_challenge_method=S256")
        .contains("client_id=repsy", "response_type=code")
        .contains("scope=openid+email+profile+groups");
  }

  @Test
  @DisplayName("A connection without extra scopes asks for the base scopes only")
  void baseScopes() {
    final var metadata = this.service.discover(this.idp.issuer());
    final var connection =
        new OidcConnectionInfo(this.idp.issuer(), "repsy", "secret-1", " ", null);

    final var uri =
        this.service.authorizationUri(
            metadata, connection, REDIRECT, "s", NONCE, new CodeVerifier());

    assertThat(uri.getRawQuery()).contains("scope=openid+email+profile&");
    assertThat(connection.toString()).doesNotContain("secret-1");
  }

  private SsoClaims signIn() {
    final OIDCProviderMetadata metadata = this.service.discover(this.idp.issuer());
    return this.service.signIn(
        metadata,
        this.idp.connection("groups"),
        REDIRECT,
        "code-1",
        new CodeVerifier(),
        NONCE::equals);
  }

  private static void expect(final ThrowingCallable call, final SsoFailure failure) {
    assertThatThrownBy(call)
        .isInstanceOfSatisfying(
            SsoProtocolException.class, e -> assertThat(e.failure()).isEqualTo(failure));
  }
}
