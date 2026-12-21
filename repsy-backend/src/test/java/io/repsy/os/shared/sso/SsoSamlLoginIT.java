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
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.sun.net.httpserver.HttpServer;
import io.repsy.os.AbstractIT;
import io.repsy.os.shared.sso.TestSamlIdentityProvider.Options;
import io.repsy.os.shared.sso.services.SsoLoginTxService;
import io.repsy.os.shared.sso.tasks.SsoSamlMetadataRefreshTask;
import io.repsy.os.shared.user.entities.User;
import io.repsy.os.shared.user.entities.UserRole;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.web.util.UriComponentsBuilder;

/**
 * SAML sign-in through the instance's SSO connection (RPS-2932), with responses a test IdP signs:
 * JIT users, the repeat sign-in, the link of an existing user, the allowed domains, every refusal
 * of the library (signature, wrapping, DOCTYPE, validity, addressing, status), an unsolicited
 * response, the replay of an assertion, the SP metadata and the IdP metadata.
 */
@DisplayName("SsoLoginController /api/auth/sso (SAML)")
class SsoSamlLoginIT extends AbstractIT {

  private static final TestSamlIdentityProvider IDP = new TestSamlIdentityProvider();
  private static final String SSO = "/api/auth/sso";
  private static final String BASE = "http://localhost";
  private static final String ENTITY_ID = BASE + SSO + "/saml/metadata";
  private static final String ACS = BASE + SSO + "/saml/acs";
  private static final String DOMAIN = "example.com";
  private static final String ERROR = "error";
  private static final String TOKEN_INVALID = "ssoTokenInvalid";
  private static final String STATE_INVALID = "ssoStateInvalid";

  @Autowired private SsoLoginTxService txService;
  @Autowired private SsoSamlMetadataRefreshTask refreshTask;

  /** A client address of its own, so the per-address cap of audited failures is this test's. */
  private String clientAddress;

  private record Started(String relayState, String requestId) {}

  @BeforeEach
  void newClientAddress() {
    this.clientAddress = "2001:db8::" + Integer.toHexString(UUID.randomUUID().hashCode() & 0xffff);
  }

  @Test
  @DisplayName("a person of an allowed domain gets a USER without a password, and signs in again")
  void justInTimeUser() throws Exception {
    this.connection(List.of(DOMAIN));
    final var local = uniqueUsername("grace");

    final var first = this.signIn("persistent-1", local + "@" + DOMAIN);

    assertThat(first).isEqualTo(local);
    assertThat(this.signIn("persistent-1", local + "@" + DOMAIN)).isEqualTo(first);
    this.entityManager.flush();
    assertThat(
            this.jdbcTemplate.queryForObject(
                "select \"hash\" from \"users\" where \"username\" = ?", String.class, first))
        .isNull();
    assertThat(this.auditRows("user.create", first)).anyMatch(d -> d.contains("\"saml\""));
    assertThat(this.auditRows("auth.login", first))
        .hasSize(2)
        .allMatch(d -> d.contains("\"saml\""));
  }

  @Test
  @DisplayName("a suspended user is refused on the next SAML sign-in (RPS-2933)")
  void suspendedUserIsRefused() throws Exception {
    this.connection(List.of(DOMAIN));
    final var email = uniqueUsername("hedy") + "@" + DOMAIN;
    final var username = this.signIn("persistent-s", email);
    this.entityManager
        .createQuery("select u from User u where u.username = :username", User.class)
        .setParameter("username", username)
        .getSingleResult()
        .setSuspendedAt(Instant.now());
    this.entityManager.flush();

    final var refused = this.postToAcs(this.respond("persistent-s", email, o -> {}));
    assertThat(param(refused, ERROR)).isEqualTo("ssoAccountSuspended");
  }

  @Test
  @DisplayName("an existing user of the same name is linked only after it signs in itself")
  void existingUserNeedsALink() throws Exception {
    this.connection(List.of());
    final var person = this.createUser(uniqueUsername("ida"), UserRole.USER);
    final var email = person.getUsername() + "@corp.example";

    final var refused = this.postToAcs(this.respond("persistent-2", email, o -> {}));
    assertThat(param(refused, ERROR)).isEqualTo("ssoLinkRequired");

    this.perform(
            post(SSO + "/links")
                .header(AUTHORIZATION, this.bearerTokenFor(person))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"token\":\"%s\"}".formatted(param(refused, "link"))))
        .andExpect(status().isNoContent());

    assertThat(this.signIn("persistent-2", email)).isEqualTo(person.getUsername());
    assertThat(this.auditRows("sso.identity.link", person.getUsername()))
        .anyMatch(d -> d.contains("\"saml\""));
  }

  @Test
  @DisplayName("an address outside the allowed domains is refused and audited")
  void domainNotAllowed() throws Exception {
    this.connection(List.of(DOMAIN));

    final var location = this.postToAcs(this.respond("persistent-3", "eve@other.example", o -> {}));

    assertThat(param(location, ERROR)).isEqualTo("ssoDomainNotAllowed");
    assertThat(this.refusalReasons())
        .anyMatch(d -> d.contains("ssoDomainNotAllowed") && d.contains("\"saml\""));
  }

  @Test
  @DisplayName("the start sends a signed AuthnRequest with HTTP-Redirect binding")
  void startSignsTheRequest() throws Exception {
    this.connection(List.of());

    final var location = this.redirect(get(SSO + "/start"));
    final var params = UriComponentsBuilder.fromUriString(location).build().getQueryParams();

    assertThat(location).startsWith(TestSamlIdentityProvider.SSO_URL + "?SAMLRequest=");
    assertThat(params.getFirst("SigAlg")).contains("rsa-sha256");
    assertThat(params.getFirst("Signature")).isNotBlank();
    assertThat(params.getFirst("RelayState")).startsWith("rss-");
  }

  @Test
  @DisplayName("unsigned, wrongly signed, expired, misaddressed and failed responses are refused")
  void badResponsesAreRefused() throws Exception {
    this.connection(List.of());
    final var email = "mallory@" + DOMAIN;

    this.expectRefusal(
        email,
        TOKEN_INVALID,
        o -> {
          o.signResponse = false;
          o.signAssertion = false;
        });
    this.expectRefusal(email, TOKEN_INVALID, o -> o.signWithOtherKey = true);
    this.expectRefusal(email, TOKEN_INVALID, o -> o.notOnOrAfter = Instant.now().minusSeconds(600));
    this.expectRefusal(email, TOKEN_INVALID, o -> o.audience = "https://other.example");
    this.expectRefusal(email, TOKEN_INVALID, o -> o.destination = "https://other.example/acs");
    this.expectRefusal(email, TOKEN_INVALID, o -> o.recipient = "https://other.example/acs");
    this.expectRefusal(email, TOKEN_INVALID, o -> o.issuer = "https://evil.example");
    this.expectRefusal(
        email, "ssoIdpError", o -> o.status = "urn:oasis:names:tc:SAML:2.0:status:Requester");
    this.expectRefusal("", "ssoEmailNotVerified", o -> o.nameIdFormat = "persistent");

    assertThat(this.refusalReasons()).hasSize(9).allMatch(d -> d.contains("\"saml\""));
  }

  @Test
  @DisplayName("a wrapped assertion, a DOCTYPE and an unsolicited response are refused")
  void attacksAreRefused() throws Exception {
    this.connection(List.of());
    final var email = "oscar@" + DOMAIN;

    final var wrapped = this.start();
    final var signed =
        IDP.responseXml(wrapped.requestId(), ACS, ENTITY_ID, "victim", o -> o.email = email);
    final var assertionStart = signed.indexOf("<saml2:Assertion");
    final var evil =
        signed
            .substring(assertionStart, signed.indexOf("</saml2:Assertion>") + 18)
            .replace("victim", "attacker");
    final var doubled =
        signed.substring(0, assertionStart) + evil + signed.substring(assertionStart);
    assertThat(param(this.postToAcs(wrapped.relayState(), base64(doubled)), ERROR))
        .isEqualTo(TOKEN_INVALID);

    final var xxe = this.start();
    final var entity =
        "<?xml version=\"1.0\"?><!DOCTYPE r [<!ENTITY x SYSTEM \"file:///etc/passwd\">]>"
            + "<samlp:Response xmlns:samlp=\"urn:oasis:names:tc:SAML:2.0:protocol\">&x;"
            + "</samlp:Response>";
    assertThat(param(this.postToAcs(xxe.relayState(), base64(entity)), ERROR))
        .isEqualTo(TOKEN_INVALID);

    final var unsolicited =
        IDP.response("_unknown", ACS, ENTITY_ID, "nobody", o -> o.email = email);
    assertThat(param(this.postToAcs(null, unsolicited), ERROR)).isEqualTo(STATE_INVALID);

    final var other = this.start();
    final var forOtherRequest =
        IDP.response("_other", ACS, ENTITY_ID, "nobody", o -> o.email = email);
    assertThat(param(this.postToAcs(other.relayState(), forOtherRequest), ERROR))
        .isEqualTo(STATE_INVALID);
  }

  @Test
  @DisplayName("a relay state works once, an assertion id signs in once, and expired ones go")
  void replayIsRefused() throws Exception {
    this.connection(List.of());
    final var email = uniqueUsername("ida") + "@" + DOMAIN;
    final var assertionId = "_" + UUID.randomUUID();
    final var started = this.start();
    final var response =
        IDP.response(
            started.requestId(),
            ACS,
            ENTITY_ID,
            "persistent-9",
            o -> {
              o.email = email;
              o.assertionId = assertionId;
            });

    assertThat(param(this.postToAcs(started.relayState(), response), ERROR)).isNull();
    assertThat(param(this.postToAcs(started.relayState(), response), ERROR))
        .isEqualTo(STATE_INVALID);

    final var again = this.start();
    final var replayed =
        IDP.response(
            again.requestId(),
            ACS,
            ENTITY_ID,
            "persistent-9",
            o -> {
              o.email = email;
              o.assertionId = assertionId;
            });
    assertThat(param(this.postToAcs(again.relayState(), replayed), ERROR)).isEqualTo(TOKEN_INVALID);

    final var past = Instant.now().minusSeconds(60);
    assertThat(this.txService.claimAssertion("_expired", past)).isTrue();
    assertThat(this.txService.claimAssertion("_expired", past)).isFalse();
    this.txService.purgeExpired();
    assertThat(this.txService.claimAssertion("_expired", past)).isTrue();
  }

  @Test
  @DisplayName("the SP metadata names the entity id, the ACS and the SP certificate")
  void spMetadata() throws Exception {
    this.perform(get(SSO + "/saml/metadata")).andExpect(status().isNotFound());
    this.connection(List.of());

    final var metadata =
        this.perform(get(SSO + "/saml/metadata"))
            .andExpect(status().isOk())
            .andExpect(content().contentTypeCompatibleWith("application/samlmetadata+xml"))
            .andReturn()
            .getResponse()
            .getContentAsString();

    assertThat(metadata)
        .contains("entityID=\"" + ENTITY_ID + "\"")
        .contains("Location=\"" + ACS + "\"")
        .contains("AuthnRequestsSigned=\"true\"")
        .contains("<ds:X509Certificate>");
  }

  @Test
  @DisplayName("the daily refresh reads the IdP from the connection's metadata URL")
  void metadataUrlIsRefreshed() throws Exception {
    final var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.createContext(
        "/metadata",
        exchange -> {
          final var bytes =
              IDP.metadata("https://idp.two.example", "https://idp.two.example/sso")
                  .getBytes(StandardCharsets.UTF_8);
          exchange.sendResponseHeaders(200, bytes.length);
          try (var out = exchange.getResponseBody()) {
            out.write(bytes);
          }
        });
    server.start();

    try {
      this.connection(List.of());
      // Set in the database, so the connection keeps the IdP fields the refresh must replace.
      this.entityManager.flush();
      this.jdbcTemplate.update(
          "update \"sso_connection\" set \"idp_metadata_url\" = ?",
          "http://127.0.0.1:" + server.getAddress().getPort() + "/metadata");
      this.entityManager.clear();

      this.refreshTask.refresh();
      this.refreshTask.refresh();
      this.entityManager.flush();

      assertThat(
              this.jdbcTemplate.queryForObject(
                  "select \"idp_entity_id\" from \"sso_connection\"", String.class))
          .isEqualTo("https://idp.two.example");
      assertThat(this.auditRows("sso.connection.update", "sso"))
          .filteredOn(d -> d.contains("idpMetadata"))
          .hasSize(1);
    } finally {
      server.stop(0);
    }
  }

  @Test
  @DisplayName("metadata that names no identity provider is 400 ssoIdpMetadataInvalid")
  void badMetadataIsRefused() throws Exception {
    this.perform(
            put("/api/sso/connection")
                .header(AUTHORIZATION, this.adminBearerToken())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"protocol\":\"SAML\",\"enabled\":true,\"idpMetadataXml\":\"<x/>\"}"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("ssoIdpMetadataInvalid"));
  }

  // ---------------------------------------------------------------------------------------------

  /** A SAML connection whose IdP is read from the test IdP's metadata document. */
  private void connection(final List<String> allowedDomains) throws Exception {
    final var domains =
        String.join(",", allowedDomains.stream().map(d -> "\"" + d + "\"").toList());
    final var metadata =
        IDP.metadata(TestSamlIdentityProvider.ENTITY_ID, TestSamlIdentityProvider.SSO_URL)
            .replace("\"", "\\\"")
            .replace("\n", "");

    this.perform(
            put("/api/sso/connection")
                .header(AUTHORIZATION, this.adminBearerToken())
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    """
                    {"protocol":"SAML","enabled":true,"groupsAttribute":"groups",
                      "idpMetadataXml":"%s","allowedDomains":[%s]}
                    """
                        .formatted(metadata, domains)))
        .andExpect(status().isCreated())
        .andExpect(jsonPath("$.idpEntityId").value(TestSamlIdentityProvider.ENTITY_ID));
  }

  private Started start() throws Exception {
    final var params =
        UriComponentsBuilder.fromUriString(this.redirect(get(SSO + "/start")))
            .build()
            .getQueryParams();

    return new Started(
        URLDecoder.decode(params.getFirst("RelayState"), StandardCharsets.UTF_8),
        TestSamlIdentityProvider.requestId(
            URLDecoder.decode(params.getFirst("SAMLRequest"), StandardCharsets.UTF_8)));
  }

  /** A started sign-in and the IdP's response to it. */
  private Started respond(final String nameId, final String email, final Consumer<Options> change)
      throws Exception {
    final var started = this.start();
    final var response =
        IDP.response(
            started.requestId(),
            ACS,
            ENTITY_ID,
            nameId,
            o -> {
              o.email = email.isEmpty() ? null : email;
              change.accept(o);
            });
    return new Started(started.relayState(), response);
  }

  private String postToAcs(final Started responded) throws Exception {
    return this.postToAcs(responded.relayState(), responded.requestId());
  }

  /** Posts a response to the ACS and answers the panel URL it redirects to. */
  private String postToAcs(final @Nullable String relayState, final String samlResponse)
      throws Exception {
    final var request =
        post(SSO + "/saml/acs")
            .contentType(MediaType.APPLICATION_FORM_URLENCODED)
            .param("SAMLResponse", samlResponse);

    if (relayState != null) {
      request.param("RelayState", relayState);
    }

    final var location = this.redirect(request);

    assertThat(location).startsWith("/sso/callback?");

    return location;
  }

  private String redirect(final MockHttpServletRequestBuilder request) throws Exception {
    return this.perform(request.with(remoteAddr(this.clientAddress)))
        .andExpect(status().isFound())
        .andExpect(header().string("Cache-Control", "no-store"))
        .andReturn()
        .getResponse()
        .getRedirectedUrl();
  }

  private String signIn(final String nameId, final String email) throws Exception {
    final var location = this.postToAcs(this.respond(nameId, email, o -> {}));

    assertThat(param(location, ERROR)).isNull();

    final var body =
        this.perform(
                post(SSO + "/sessions")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{\"code\":\"%s\"}".formatted(param(location, "code"))))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsString();

    return JsonPath.read(body, "$.username");
  }

  private void expectRefusal(final String email, final String code, final Consumer<Options> change)
      throws Exception {
    assertThat(param(this.postToAcs(this.respond("persistent-x", email, change)), ERROR))
        .isEqualTo(code);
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

  /** The details of the refused SSO sign-ins of this test's client address. */
  private List<String> refusalReasons() {
    return this.jdbcTemplate.queryForList(
        "select coalesce(\"details\", '') from \"audit_event\" where \"action\" = 'auth.login'"
            + " and \"outcome\" <> 'SUCCESS' and \"target_type\" = 'sso-connection'"
            + " and \"source_ip\" = ?",
        String.class,
        this.clientAddress);
  }

  private static String base64(final String xml) {
    return Base64.getEncoder().encodeToString(xml.getBytes(StandardCharsets.UTF_8));
  }

  private static @Nullable String param(final String location, final String name) {
    final var values =
        UriComponentsBuilder.fromUri(URI.create(location)).build().getQueryParams().get(name);
    return values == null ? null : values.getFirst();
  }
}
