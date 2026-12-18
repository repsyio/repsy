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
package io.repsy.os.shared.sso;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.http.HttpHeaders.AUTHORIZATION;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.nimbusds.jwt.JWTClaimsSet;
import io.repsy.os.AbstractIT;
import io.repsy.os.shared.sso.services.SsoLoginTxService;
import io.repsy.os.shared.user.entities.UserRole;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.UnaryOperator;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.web.util.UriComponentsBuilder;

/**
 * OIDC sign-in through the instance's SSO connection (RPS-2931), against an IdP on 127.0.0.1 that
 * signs its ID tokens with a test key: JIT users, the repeat sign-in, the link of an existing user,
 * the allowed domains, every refusal of the ID token and the audit rows.
 */
@DisplayName("SsoLoginController /api/auth/sso (OIDC)")
class SsoOidcLoginIT extends AbstractIT {

  private static final TestIdentityProvider IDP = new TestIdentityProvider();
  private static final String SSO = "/api/auth/sso";
  private static final String DOMAIN = "example.com";
  private static final String ERROR = "error";
  private static final String TOKEN_INVALID = "ssoTokenInvalid";

  @Autowired private SsoLoginTxService txService;

  /** A client address of its own, so the per-address cap of audited failures is this test's. */
  private String clientAddress;

  private record Started(String state, String nonce) {}

  @AfterAll
  static void stopIdp() {
    IDP.close();
  }

  @BeforeEach
  void newClientAddress() {
    this.clientAddress = "2001:db8::" + Integer.toHexString(UUID.randomUUID().hashCode() & 0xffff);
  }

  @Test
  @DisplayName("a person of an allowed domain gets a USER without a password, and signs in again")
  void justInTimeUser() throws Exception {
    this.connection(true, List.of(DOMAIN));
    final var local = uniqueUsername("ada");

    final var first = this.signIn("subject-1", local + "@" + DOMAIN, b -> b);

    assertThat(first).isEqualTo(local);
    assertThat(IDP.lastAuthorization()).startsWith("Basic ");
    assertThat(this.signIn("subject-1", local + "@" + DOMAIN, b -> b)).isEqualTo(first);

    final var user = this.userRow(first);
    assertThat(user.get("hash")).isNull();
    assertThat(user).containsEntry("role", "USER");
    assertThat(user.get("sso_connection_id")).isNotNull();
    assertThat(this.auditRows("user.create", first)).anyMatch(d -> d.contains("\"oidc\""));
    assertThat(this.auditRows("auth.login", first)).anyMatch(d -> d.contains("\"oidc\""));
  }

  @Test
  @DisplayName("the username is the preferred username, made unique against linked users")
  void preferredUsernameMadeUnique() throws Exception {
    this.connection(true, List.of());
    final var name = uniqueUsername("lin");

    final var first =
        this.signIn("subject-a", "a@any.org", b -> b.claim("preferred_username", name));
    final var second =
        this.signIn("subject-b", "b@any.org", b -> b.claim("preferred_username", name));

    assertThat(first).isEqualTo(name);
    assertThat(second).isEqualTo(name + "-2");
  }

  @Test
  @DisplayName("an existing user of the same name is linked only after it signs in itself")
  void existingUserNeedsALink() throws Exception {
    this.connection(true, List.of());
    final var person = this.createUser(uniqueUsername("bob"), UserRole.USER);
    final var other = this.createUser(uniqueUsername("eve"), UserRole.USER);
    final var email = person.getUsername() + "@corp.example";

    final var refused = this.callback("subject-2", email, b -> b);
    assertThat(param(refused, ERROR)).isEqualTo("ssoLinkRequired");
    assertThat(param(refused, "code")).isNull();
    final var link = param(refused, "link");

    this.perform(this.linkRequest(this.bearerTokenFor(other), link))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("ssoLinkInvalid"));
    this.perform(this.linkRequest(this.bearerTokenFor(person), link))
        .andExpect(status().isNoContent());

    assertThat(this.signIn("subject-2", email, b -> b)).isEqualTo(person.getUsername());
    assertThat(this.userRow(person.getUsername()).get("sso_connection_id")).isNotNull();
    assertThat(this.userRow(person.getUsername()).get("hash")).isNotNull();
    assertThat(this.auditRows("sso.identity.link", person.getUsername())).isNotEmpty();
  }

  @Test
  @DisplayName("a linked ADMIN keeps its password and is not managed")
  void adminIsNeverManaged() throws Exception {
    this.connection(true, List.of());
    final var admin = this.createUser(uniqueUsername("root"), UserRole.ADMIN);

    final var link =
        param(this.callback("subject-3", admin.getUsername() + "@corp.example", b -> b), "link");
    this.perform(this.linkRequest(this.bearerTokenFor(admin), link))
        .andExpect(status().isNoContent());

    assertThat(this.userRow(admin.getUsername()).get("sso_connection_id")).isNull();
  }

  @Test
  @DisplayName("an address outside the allowed domains is refused and audited")
  void domainNotAllowed() throws Exception {
    this.connection(true, List.of(DOMAIN));

    final var location = this.callback("subject-4", "carl@other.org", b -> b);

    assertThat(param(location, ERROR)).isEqualTo("ssoDomainNotAllowed");
    assertThat(this.refusalReasons()).anyMatch(r -> r.contains("ssoDomainNotAllowed"));
  }

  @Test
  @DisplayName("a tampered state, nonce, audience, issuer, expiry or key is refused and audited")
  void badTokensAreRefused() throws Exception {
    this.connection(true, List.of());
    final var email = "mallory@" + DOMAIN;

    final var tampered = this.start(null);
    assertThat(param(this.finish(tampered.state() + "x"), ERROR)).isEqualTo("ssoStateInvalid");

    this.expectRefusal(email, TOKEN_INVALID, b -> b.claim("nonce", "another"));
    this.expectRefusal(email, TOKEN_INVALID, b -> b.audience("another-client"));
    this.expectRefusal(email, TOKEN_INVALID, b -> b.issuer("https://evil.example"));
    this.expectRefusal(email, TOKEN_INVALID, b -> b.expirationTime(new Date(1_000_000_000_000L)));
    this.expectRefusal(email, "ssoEmailNotVerified", b -> b.claim("email_verified", false));

    final var started = this.start(null);
    IDP.nextIdTokenOfUnknownKey(IDP.claims("subject-5", email, started.nonce()).build());
    assertThat(param(this.finish(started.state()), ERROR)).isEqualTo(TOKEN_INVALID);

    final var denied = this.start(null);
    final var location =
        this.redirect(
            get(SSO + "/oidc/callback")
                .param("state", denied.state())
                .param(ERROR, "access_denied"));
    assertThat(param(location, ERROR)).isEqualTo("ssoIdpError");

    assertThat(this.userCount("mallory")).isZero();
    assertThat(this.refusalReasons()).hasSizeGreaterThanOrEqualTo(8);
  }

  @Test
  @DisplayName("a hand-off code works once, and its answer is never stored")
  void handoffWorksOnce() throws Exception {
    this.connection(true, List.of());
    final var code =
        param(this.callback("subject-6", uniqueUsername("hal") + "@x.org", b -> b), "code");

    this.perform(this.sessionRequest(code))
        .andExpect(status().isOk())
        .andExpect(header().string("Cache-Control", "no-store"))
        .andExpect(jsonPath("$.token").isNotEmpty());
    this.perform(this.sessionRequest(code))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("ssoHandoffInvalid"));
  }

  @Test
  @DisplayName("a start needs an enabled connection, and returnUrl stays in the panel")
  void startChecksTheConnection() throws Exception {
    assertThat(param(this.redirect(get(SSO + "/start")), ERROR)).isEqualTo("ssoNotConfigured");

    this.connection(false, List.of());
    assertThat(param(this.redirect(get(SSO + "/start")), ERROR)).isEqualTo("ssoConnectionDisabled");

    this.entityManager.flush();
    this.jdbcTemplate.update("update \"sso_connection\" set \"enabled\" = true");
    this.entityManager.clear();
    final var outside = this.redirect(get(SSO + "/start").param("returnUrl", "//evil.example"));
    assertThat(outside).startsWith(IDP.issuer() + "/authorize");
    assertThat(URLDecoder.decode(param(outside, "redirect_uri"), StandardCharsets.UTF_8))
        .isEqualTo("http://localhost" + SSO + "/oidc/callback");

    final var started = this.start("/repos");
    IDP.nextIdToken(IDP.claims("subject-7", "rex@x.org", started.nonce()).build());
    assertThat(param(this.finish(started.state()), "returnUrl")).isEqualTo("/repos");

    final var dropped = this.start("//evil.example");
    IDP.nextIdToken(IDP.claims("subject-7", "rex@x.org", dropped.nonce()).build());
    assertThat(param(this.finish(dropped.state()), "returnUrl")).isNull();
  }

  @Test
  @DisplayName("the sign-in page learns only whether SSO is on, and its protocol, without a login")
  void statusTellsOnlyWhetherSsoIsOn() throws Exception {
    this.perform(get(SSO))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.enabled").value(false))
        .andExpect(jsonPath("$.protocol").doesNotExist());

    this.connection(false, List.of(DOMAIN));
    this.perform(get(SSO)).andExpect(status().isOk()).andExpect(jsonPath("$.enabled").value(false));

    this.entityManager.flush();
    this.jdbcTemplate.update("update \"sso_connection\" set \"enabled\" = true");
    this.entityManager.clear();
    this.perform(get(SSO))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.enabled").value(true))
        .andExpect(jsonPath("$.protocol").value("OIDC"))
        .andExpect(jsonPath("$.issuer").doesNotExist())
        .andExpect(jsonPath("$.clientId").doesNotExist())
        .andExpect(jsonPath("$.allowedDomains").doesNotExist());
  }

  @Test
  @DisplayName("expired sign-in requests are purged")
  void purgesExpiredRequests() throws Exception {
    this.connection(true, List.of());
    this.start(null);
    this.entityManager.flush();
    this.jdbcTemplate.update(
        "update \"sso_login_request\" set \"expires_at\" = now() - interval '1' hour");

    this.txService.purgeExpired();
    this.entityManager.flush();

    assertThat(
            this.jdbcTemplate.queryForObject(
                "select count(*) from \"sso_login_request\"", Integer.class))
        .isZero();
  }

  // ---------------------------------------------------------------------------------------------

  /** Sets up the connection (https issuer, as the API takes), then points it at the test IdP. */
  private void connection(final boolean enabled, final List<String> allowedDomains)
      throws Exception {
    final var domains =
        String.join(",", allowedDomains.stream().map(d -> "\"" + d + "\"").toList());

    this.perform(
            put("/api/sso/connection")
                .header(AUTHORIZATION, this.adminBearerToken())
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    """
                    {"protocol":"OIDC","enabled":%s,"issuer":"https://idp.example.test",
                      "clientId":"repsy","clientSecret":"s3cret","allowedDomains":[%s]}
                    """
                        .formatted(enabled, domains)))
        .andExpect(status().isCreated());

    // The connection API takes https issuers only; the test IdP is plain http on 127.0.0.1.
    this.entityManager.flush();
    this.jdbcTemplate.update("update \"sso_connection\" set \"issuer\" = ?", IDP.issuer());
    this.entityManager.clear();
  }

  private Started start(final @Nullable String returnUrl) throws Exception {
    final var request = get(SSO + "/start");
    if (returnUrl != null) {
      request.param("returnUrl", returnUrl);
    }
    final var params =
        UriComponentsBuilder.fromUriString(this.redirect(request)).build().getQueryParams();

    assertThat(params.getFirst("client_id")).isEqualTo(TestIdentityProvider.CLIENT_ID);
    assertThat(params.getFirst("code_challenge_method")).isEqualTo("S256");

    return new Started(params.getFirst("state"), params.getFirst("nonce"));
  }

  private String finish(final String state) throws Exception {
    return this.redirect(get(SSO + "/oidc/callback").param("state", state).param("code", "abc"));
  }

  private String redirect(final MockHttpServletRequestBuilder request) throws Exception {
    final var location =
        this.perform(request.with(remoteAddr(this.clientAddress)))
            .andExpect(status().isFound())
            .andExpect(header().string("Cache-Control", "no-store"))
            .andReturn()
            .getResponse()
            .getRedirectedUrl();

    assertThat(location).isNotNull().doesNotContain("eyJ");

    return location;
  }

  private String callback(
      final String subject, final String email, final UnaryOperator<JWTClaimsSet.Builder> change)
      throws Exception {
    final var started = this.start(null);
    IDP.nextIdToken(subject, email, started.nonce(), change);
    final var location = this.finish(started.state());

    assertThat(location).startsWith("/sso/callback?");

    return location;
  }

  private String signIn(
      final String subject, final String email, final UnaryOperator<JWTClaimsSet.Builder> change)
      throws Exception {
    final var location = this.callback(subject, email, change);

    assertThat(param(location, ERROR)).isNull();

    final var body =
        this.perform(this.sessionRequest(param(location, "code")))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsString();

    return JsonPath.read(body, "$.username");
  }

  private void expectRefusal(
      final String email, final String code, final UnaryOperator<JWTClaimsSet.Builder> change)
      throws Exception {
    final var started = this.start(null);
    IDP.nextIdToken("subject-5", email, started.nonce(), change);

    assertThat(param(this.finish(started.state()), ERROR)).isEqualTo(code);
  }

  private MockHttpServletRequestBuilder sessionRequest(final @Nullable String code) {
    return post(SSO + "/sessions")
        .contentType(MediaType.APPLICATION_JSON)
        .content("{\"code\":\"%s\"}".formatted(code));
  }

  private MockHttpServletRequestBuilder linkRequest(
      final String bearer, final @Nullable String token) {
    return post(SSO + "/links")
        .header(AUTHORIZATION, bearer)
        .contentType(MediaType.APPLICATION_JSON)
        .content("{\"token\":\"%s\"}".formatted(token));
  }

  private Map<String, Object> userRow(final String username) {
    this.entityManager.flush();
    return this.jdbcTemplate.queryForMap(
        "select \"hash\", \"role\", \"sso_connection_id\" from \"users\" where \"username\" = ?",
        username);
  }

  private int userCount(final String prefix) {
    this.entityManager.flush();
    return this.jdbcTemplate.queryForObject(
        "select count(*) from \"users\" where \"username\" like ?", Integer.class, prefix + "%");
  }

  /** The details of the successful audit rows of {@code action} on {@code targetName}. */
  private List<String> auditRows(final String action, final String targetName) {
    this.entityManager.flush();
    return this.jdbcTemplate.queryForList(
        "select coalesce(\"details\", '') from \"audit_event\" where \"action\" = ?"
            + " and \"target_name\" = ? and \"outcome\" = 'SUCCESS'",
        String.class,
        action,
        targetName);
  }

  /** The reasons of the refused SSO sign-ins of this test's client address. */
  private List<String> refusalReasons() {
    return this.jdbcTemplate.queryForList(
        "select \"details\" from \"audit_event\" where \"action\" = 'auth.login'"
            + " and \"outcome\" <> 'SUCCESS' and \"target_type\" = 'sso-connection'"
            + " and \"source_ip\" = ?",
        String.class,
        this.clientAddress);
  }

  private static @Nullable String param(final String location, final String name) {
    final var values =
        UriComponentsBuilder.fromUri(URI.create(location)).build().getQueryParams().get(name);
    return values == null ? null : values.getFirst();
  }
}
