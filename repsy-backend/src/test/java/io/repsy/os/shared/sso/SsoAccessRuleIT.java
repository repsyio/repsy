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
import static org.hamcrest.Matchers.startsWith;
import static org.springframework.http.HttpHeaders.AUTHORIZATION;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import io.repsy.os.AbstractIT;
import io.repsy.os.shared.user.entities.UserRole;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.web.util.UriComponentsBuilder;

/**
 * The access rules of the SSO connection (RPS-2934): their API, and how an OIDC or SAML sign-in
 * with the IdP's groups adds and removes the team memberships and the ADMIN role that rules made,
 * while what an ADMIN granted by hand and the last ADMIN with a password stay.
 */
@DisplayName("SsoConnectionController /api/sso/connection/access-rules and their sign-in")
class SsoAccessRuleIT extends AbstractIT {

  private static final TestIdentityProvider IDP = new TestIdentityProvider();
  private static final TestSamlIdentityProvider SAML_IDP = new TestSamlIdentityProvider();
  private static final String SSO = "/api/auth/sso";
  private static final String RULES = "/api/sso/connection/access-rules";
  private static final String DEV = "dev";
  private static final String ADMINS = "repsy-admins";

  private String admin;
  private String team;

  @AfterAll
  static void stopIdp() {
    IDP.close();
  }

  @BeforeEach
  void connectionAndTeam() throws Exception {
    this.admin = this.adminBearerToken();
    this.perform(
            this.asAdmin(put("/api/sso/connection"))
                .content(
                    """
                    {"protocol":"OIDC","enabled":true,"issuer":"https://idp.example.test",
                      "clientId":"repsy","clientSecret":"s3cret","groupsClaim":"groups"}
                    """))
        .andExpect(status().isCreated());
    // The connection API takes https issuers only; the test IdP is plain http on 127.0.0.1.
    this.entityManager.flush();
    this.jdbcTemplate.update("update \"sso_connection\" set \"issuer\" = ?", IDP.issuer());
    this.entityManager.clear();

    this.team = this.createTeam();
  }

  @Nested
  @DisplayName("at sign-in")
  class SignIn {

    @Test
    @DisplayName("a user in a group joins its team and leaves it after leaving the group")
    void teamAddedAndRemoved() throws Exception {
      final var ruleId = SsoAccessRuleIT.this.createRule(DEV, SsoAccessRuleIT.this.team, null);

      final var user = SsoAccessRuleIT.this.signIn("s-team", List.of(DEV, "other"));

      assertThat(SsoAccessRuleIT.this.membership(user)).isEqualTo("SSO");
      assertThat(SsoAccessRuleIT.this.memberEvents("team.member-add", user))
          .singleElement()
          .satisfies(d -> assertThat(d).contains("\"rule\":\"" + ruleId + "\""));

      SsoAccessRuleIT.this.signIn("s-team", List.of());

      assertThat(SsoAccessRuleIT.this.membership(user)).isNull();
      assertThat(SsoAccessRuleIT.this.memberEvents("team.member-remove", user)).hasSize(1);
    }

    @Test
    @DisplayName("a rule of no group puts every SSO user in its team")
    void everyUserRule() throws Exception {
      SsoAccessRuleIT.this.createRule(null, SsoAccessRuleIT.this.team, null);

      final var user = SsoAccessRuleIT.this.signIn("s-every", List.of());

      assertThat(SsoAccessRuleIT.this.membership(user)).isEqualTo("SSO");
    }

    @Test
    @DisplayName("a membership granted by hand stays when the user is in no group")
    void handMadeMembershipStays() throws Exception {
      SsoAccessRuleIT.this.createRule(DEV, SsoAccessRuleIT.this.team, null);
      final var user = SsoAccessRuleIT.this.signIn("s-hand", List.of(DEV));

      // The ADMIN adds the member a rule made: the membership becomes theirs.
      SsoAccessRuleIT.this
          .perform(
              SsoAccessRuleIT.this.asAdmin(
                  put("/api/teams/{teamSlug}/members/{username}", SsoAccessRuleIT.this.team, user)))
          .andExpect(status().isOk());
      SsoAccessRuleIT.this.signIn("s-hand", List.of());

      assertThat(SsoAccessRuleIT.this.membership(user)).isEqualTo("MANUAL");
    }

    @Test
    @DisplayName("a suspension takes back the team and the ADMIN role that rules gave")
    void suspensionTakesBackRuleGrants() throws Exception {
      SsoAccessRuleIT.this.createRule(DEV, SsoAccessRuleIT.this.team, null);
      SsoAccessRuleIT.this.createRule(ADMINS, null, UserRole.ADMIN);

      final var user = SsoAccessRuleIT.this.signIn("s-suspend", List.of(DEV, ADMINS));

      assertThat(SsoAccessRuleIT.this.membership(user)).isEqualTo("SSO");
      assertThat(SsoAccessRuleIT.this.role(user)).isEqualTo("ADMIN/SSO");

      SsoAccessRuleIT.this
          .perform(
              SsoAccessRuleIT.this.asAdmin(
                  post("/api/users/{userId}/actions/suspend", SsoAccessRuleIT.this.userId(user))))
          .andExpect(status().isOk());

      assertThat(SsoAccessRuleIT.this.membership(user)).isNull();
      assertThat(SsoAccessRuleIT.this.role(user)).isEqualTo("USER/MANUAL");
    }

    @Test
    @DisplayName("a user in the admin group becomes ADMIN and loses it when removed from it")
    void adminAddedAndRemoved() throws Exception {
      final var ruleId = SsoAccessRuleIT.this.createRule(ADMINS, null, UserRole.ADMIN);

      final var user = SsoAccessRuleIT.this.signIn("s-admin", List.of(ADMINS));

      assertThat(SsoAccessRuleIT.this.role(user)).isEqualTo("ADMIN/SSO");
      assertThat(SsoAccessRuleIT.this.userUpdates(user))
          .singleElement()
          .satisfies(d -> assertThat(d).contains("\"rule\":\"" + ruleId + "\"", "\"ADMIN\""));

      SsoAccessRuleIT.this.signIn("s-admin", List.of());

      assertThat(SsoAccessRuleIT.this.role(user)).isEqualTo("USER/MANUAL");
      assertThat(SsoAccessRuleIT.this.userUpdates(user)).hasSize(2);
    }

    @Test
    @DisplayName("an ADMIN role granted by hand stays when the user is in no group")
    void handMadeAdminStays() throws Exception {
      SsoAccessRuleIT.this.createRule(ADMINS, null, UserRole.ADMIN);
      final var user = SsoAccessRuleIT.this.signIn("s-hand-admin", List.of());
      final var userId = SsoAccessRuleIT.this.userId(user);

      SsoAccessRuleIT.this
          .perform(
              SsoAccessRuleIT.this
                  .asAdmin(put("/api/users/{userId}", userId))
                  .content("{\"username\":\"%s\",\"role\":\"ADMIN\"}".formatted(user)))
          .andExpect(status().isOk());
      SsoAccessRuleIT.this.signIn("s-hand-admin", List.of());

      assertThat(SsoAccessRuleIT.this.role(user)).isEqualTo("ADMIN/MANUAL");
    }

    @Test
    @DisplayName("the last ADMIN with a password keeps a role a rule gave")
    void lastLocalAdminStays() throws Exception {
      SsoAccessRuleIT.this.createRule(ADMINS, null, UserRole.ADMIN);
      final var local = SsoAccessRuleIT.this.createUser(uniqueUsername("local"), UserRole.ADMIN);
      SsoAccessRuleIT.this.entityManager.flush();
      SsoAccessRuleIT.this.jdbcTemplate.update(
          "update \"users\" set \"role_source\" = 'SSO' where \"id\" = ?", local.getId());
      SsoAccessRuleIT.this.linkIdentity("s-local", local.getId());
      // A rule-made ADMIN without a password: not a break-glass ADMIN.
      SsoAccessRuleIT.this.signIn("s-jit-admin", List.of(ADMINS));
      SsoAccessRuleIT.this.deleteOtherPasswordAdmins(local.getId());

      SsoAccessRuleIT.this.signIn("s-local", List.of());

      assertThat(SsoAccessRuleIT.this.role(local.getUsername())).isEqualTo("ADMIN/SSO");
    }

    @Test
    @DisplayName("a SAML sign-in takes the groups from the groups attribute")
    void samlGroups() throws Exception {
      SsoAccessRuleIT.this.createRule(DEV, SsoAccessRuleIT.this.team, null);
      SsoAccessRuleIT.this.createRule(ADMINS, null, UserRole.ADMIN);
      SsoAccessRuleIT.this.samlConnection();

      final var user = SsoAccessRuleIT.this.samlSignIn("n-saml", List.of(DEV, ADMINS));

      assertThat(SsoAccessRuleIT.this.membership(user)).isEqualTo("SSO");
      assertThat(SsoAccessRuleIT.this.role(user)).isEqualTo("ADMIN/SSO");

      SsoAccessRuleIT.this.samlSignIn("n-saml", List.of());

      assertThat(SsoAccessRuleIT.this.membership(user)).isNull();
      assertThat(SsoAccessRuleIT.this.role(user)).isEqualTo("USER/MANUAL");
    }

    @Test
    @DisplayName("a deleted rule's membership is taken back at the next sign-in")
    void deletedRule() throws Exception {
      final var ruleId = SsoAccessRuleIT.this.createRule(DEV, SsoAccessRuleIT.this.team, null);
      final var user = SsoAccessRuleIT.this.signIn("s-deleted", List.of(DEV));

      SsoAccessRuleIT.this
          .perform(SsoAccessRuleIT.this.asAdmin(delete(RULES + "/{ruleId}", ruleId)))
          .andExpect(status().isNoContent());

      assertThat(SsoAccessRuleIT.this.membership(user)).isEqualTo("SSO");

      SsoAccessRuleIT.this.signIn("s-deleted", List.of(DEV));

      assertThat(SsoAccessRuleIT.this.membership(user)).isNull();
      assertThat(SsoAccessRuleIT.this.memberEvents("team.member-remove", user))
          .singleElement()
          .satisfies(d -> assertThat(d).contains("\"rule\":\"\""));
    }

    @Test
    @DisplayName("a rule moved to the ADMIN role takes the team back and gives the role")
    void changedRule() throws Exception {
      final var ruleId = SsoAccessRuleIT.this.createRule(DEV, SsoAccessRuleIT.this.team, null);
      final var user = SsoAccessRuleIT.this.signIn("s-changed", List.of(DEV));

      SsoAccessRuleIT.this
          .perform(
              SsoAccessRuleIT.this
                  .asAdmin(put(RULES + "/{ruleId}", ruleId))
                  .content("{\"group\":\"dev\",\"role\":\"ADMIN\"}"))
          .andExpect(status().isOk())
          .andExpect(jsonPath("$.team").doesNotExist())
          .andExpect(jsonPath("$.role").value("ADMIN"));
      SsoAccessRuleIT.this.signIn("s-changed", List.of(DEV));

      assertThat(SsoAccessRuleIT.this.membership(user)).isNull();
      assertThat(SsoAccessRuleIT.this.role(user)).isEqualTo("ADMIN/SSO");
    }
  }

  @Nested
  @DisplayName("the API")
  class Api {

    @Test
    @DisplayName("lists the rules and records their audit events")
    void listAndAudit() throws Exception {
      final var ruleId = SsoAccessRuleIT.this.createRule(DEV, SsoAccessRuleIT.this.team, null);
      SsoAccessRuleIT.this.createRule(null, null, UserRole.ADMIN);

      SsoAccessRuleIT.this
          .perform(SsoAccessRuleIT.this.asAdmin(get(RULES)))
          .andExpect(status().isOk())
          .andExpect(jsonPath("$[0].id").value(ruleId.toString()))
          .andExpect(jsonPath("$[0].group").value(DEV))
          .andExpect(jsonPath("$[0].team").value(SsoAccessRuleIT.this.team))
          .andExpect(jsonPath("$[1].group").doesNotExist())
          .andExpect(jsonPath("$[1].role").value("ADMIN"));

      assertThat(SsoAccessRuleIT.this.ruleEvents("sso.access-rule.create")).hasSize(2);
    }

    @Test
    @DisplayName("deleting a team deletes its rules")
    void teamDeleteDeletesRules() throws Exception {
      SsoAccessRuleIT.this.createRule(DEV, SsoAccessRuleIT.this.team, null);

      SsoAccessRuleIT.this
          .perform(
              SsoAccessRuleIT.this.asAdmin(
                  delete("/api/teams/{teamSlug}", SsoAccessRuleIT.this.team)))
          .andExpect(status().isNoContent());

      SsoAccessRuleIT.this
          .perform(SsoAccessRuleIT.this.asAdmin(get(RULES)))
          .andExpect(jsonPath("$.length()").value(0));
    }

    @Test
    @DisplayName("a rule needs exactly one of a team and a role")
    void exactlyOneTarget() throws Exception {
      SsoAccessRuleIT.this.expectCreate(
          "{\"team\":\"%s\",\"role\":\"ADMIN\"}".formatted(SsoAccessRuleIT.this.team),
          400,
          "validationError");
      SsoAccessRuleIT.this.expectCreate("{\"group\":\"dev\"}", 400, "validationError");
      SsoAccessRuleIT.this.expectCreate("{\"team\":\"no-such-team\"}", 404, "teamNotFound");
    }

    @Test
    @DisplayName("the same rule twice is a conflict, and an unknown rule is not found")
    void duplicateAndUnknown() throws Exception {
      SsoAccessRuleIT.this.createRule(DEV, null, UserRole.ADMIN);

      SsoAccessRuleIT.this.expectCreate(
          "{\"group\":\" dev \",\"role\":\"ADMIN\"}", 409, "ssoAccessRuleExists");
      SsoAccessRuleIT.this
          .perform(SsoAccessRuleIT.this.asAdmin(delete(RULES + "/{ruleId}", UUID.randomUUID())))
          .andExpect(status().isNotFound())
          .andExpect(jsonPath("$.code").value("ssoAccessRuleNotFound"));
    }

    @Test
    @DisplayName("a connection holds at most 100 rules")
    void ruleLimit() throws Exception {
      SsoAccessRuleIT.this.entityManager.flush();
      SsoAccessRuleIT.this.jdbcTemplate.update(
          "insert into \"sso_access_rule\" (\"id\", \"connection_id\", \"group_name\", \"role\","
              + " \"created_at\", \"updated_at\") select gen_random_uuid(), c.\"id\", 'g' || n,"
              + " 'ADMIN', now(), now() from \"sso_connection\" c, generate_series(1, 100) n");

      SsoAccessRuleIT.this.expectCreate("{\"role\":\"ADMIN\"}", 400, "ssoAccessRuleLimitReached");
    }

    @Test
    @DisplayName("is for an ADMIN, and answers 404 while no connection is set up")
    void adminOnly() throws Exception {
      SsoAccessRuleIT.this
          .perform(get(RULES).header(AUTHORIZATION, SsoAccessRuleIT.this.userBearerToken()))
          .andExpect(status().isForbidden());

      SsoAccessRuleIT.this
          .perform(SsoAccessRuleIT.this.asAdmin(delete("/api/sso/connection")))
          .andExpect(status().isNoContent());

      SsoAccessRuleIT.this
          .perform(SsoAccessRuleIT.this.asAdmin(get(RULES)))
          .andExpect(status().isNotFound())
          .andExpect(jsonPath("$.code").value("ssoConnectionNotFound"));
    }
  }

  // ---------------------------------------------------------------------------------------------

  private MockHttpServletRequestBuilder asAdmin(final MockHttpServletRequestBuilder request) {
    return request.header(AUTHORIZATION, this.admin).contentType(MediaType.APPLICATION_JSON);
  }

  private String createTeam() throws Exception {
    final var body =
        this.perform(
                this.asAdmin(post("/api/teams"))
                    .content("{\"name\":\"dev-%s\"}".formatted(randomTag())))
            .andExpect(status().isCreated())
            .andReturn()
            .getResponse()
            .getContentAsString();

    return JsonPath.read(body, "$.slug");
  }

  private UUID createRule(
      final @Nullable String group, final @Nullable String teamSlug, final @Nullable UserRole role)
      throws Exception {
    final var body =
        "{\"group\":%s,\"team\":%s,\"role\":%s}"
            .formatted(quoted(group), quoted(teamSlug), quoted(role == null ? null : role.name()));
    final var response =
        this.perform(this.asAdmin(post(RULES)).content(body))
            .andExpect(status().isCreated())
            .andExpect(header().string("Location", startsWith(RULES + "/")))
            .andReturn()
            .getResponse()
            .getContentAsString();

    return UUID.fromString(JsonPath.read(response, "$.id"));
  }

  private void expectCreate(final String body, final int status, final String code)
      throws Exception {
    this.perform(this.asAdmin(post(RULES)).content(body))
        .andExpect(status().is(status))
        .andExpect(jsonPath("$.code").value(code));
  }

  /** Signs {@code subject} in with {@code groups} and returns the username it signed in to. */
  private String signIn(final String subject, final List<String> groups) throws Exception {
    final var authorize = this.redirectOf(get(SSO + "/start"));
    final var nonce = param(authorize, "nonce");
    IDP.nextIdToken(subject, subject + "@example.com", nonce, b -> b.claim("groups", groups));
    final var callback =
        this.redirectOf(
            get(SSO + "/oidc/callback")
                .param("state", param(authorize, "state"))
                .param("code", "abc"));

    return this.session(callback);
  }

  /** Switches the connection to SAML, with the test IdP's metadata and groups attribute. */
  private void samlConnection() throws Exception {
    final var metadata =
        SAML_IDP
            .metadata(TestSamlIdentityProvider.ENTITY_ID, TestSamlIdentityProvider.SSO_URL)
            .replace("\"", "\\\"")
            .replace("\n", "");

    this.perform(
            this.asAdmin(put("/api/sso/connection"))
                .content(
                    """
                    {"protocol":"SAML","enabled":true,"groupsAttribute":"groups",
                      "idpMetadataXml":"%s"}
                    """
                        .formatted(metadata)))
        .andExpect(status().isOk());
  }

  /** Signs {@code nameId} in over SAML with {@code groups}; answers the username. */
  private String samlSignIn(final String nameId, final List<String> groups) throws Exception {
    final var params =
        UriComponentsBuilder.fromUriString(this.redirectOf(get(SSO + "/start")))
            .build()
            .getQueryParams();
    final var requestId =
        TestSamlIdentityProvider.requestId(
            URLDecoder.decode(params.getFirst("SAMLRequest"), StandardCharsets.UTF_8));
    final var response =
        SAML_IDP.response(
            requestId,
            "http://localhost" + SSO + "/saml/acs",
            "http://localhost" + SSO + "/saml/metadata",
            nameId,
            o -> {
              o.email = nameId + "@example.com";
              o.groups = groups;
            });
    final var callback =
        this.redirectOf(
            post(SSO + "/saml/acs")
                .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .param("SAMLResponse", response)
                .param(
                    "RelayState",
                    URLDecoder.decode(params.getFirst("RelayState"), StandardCharsets.UTF_8)));

    return this.session(callback);
  }

  private String redirectOf(final MockHttpServletRequestBuilder request) throws Exception {
    return this.perform(request)
        .andExpect(status().isFound())
        .andReturn()
        .getResponse()
        .getRedirectedUrl();
  }

  /** Exchanges the hand-off code of a callback for a session; answers the username. */
  private String session(final @Nullable String callback) throws Exception {
    final var session =
        this.perform(
                post(SSO + "/sessions")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{\"code\":\"%s\"}".formatted(param(callback, "code"))))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsString();

    this.entityManager.flush();
    this.entityManager.clear();

    return JsonPath.read(session, "$.username");
  }

  private void linkIdentity(final String subject, final UUID userId) {
    this.jdbcTemplate.update(
        "insert into \"sso_identity\" (\"id\", \"connection_id\", \"subject\", \"user_id\","
            + " \"email\", \"created_at\", \"last_login_at\") select gen_random_uuid(), \"id\", ?,"
            + " ?, ?, now(), now() from \"sso_connection\"",
        subject,
        userId,
        subject + "@example.com");
  }

  /** Leaves {@code keep} the only ADMIN with a password; the rollback brings the others back. */
  private void deleteOtherPasswordAdmins(final UUID keep) {
    this.entityManager.flush();
    this.jdbcTemplate.update(
        "delete from \"users\" where \"role\" = 'ADMIN' and \"hash\" is not null and \"id\" <> ?",
        keep);
    this.entityManager.clear();
  }

  private UUID userId(final String username) {
    return this.jdbcTemplate.queryForObject(
        "select \"id\" from \"users\" where \"username\" = ?", UUID.class, username);
  }

  /** The role of a user and who gave it, as {@code ADMIN/SSO}. */
  private String role(final String username) {
    this.entityManager.flush();
    return this.jdbcTemplate.queryForObject(
        "select \"role\" || '/' || \"role_source\" from \"users\" where \"username\" = ?",
        String.class,
        username);
  }

  /** The source of the user's membership of the test's team, or null when it is not a member. */
  private @Nullable String membership(final String username) {
    this.entityManager.flush();
    return this.jdbcTemplate
        .queryForList(
            "select m.\"source\" from \"team_member\" m join \"team\" t on t.\"id\" = m.\"team_id\""
                + " join \"users\" u on u.\"id\" = m.\"user_id\""
                + " where t.\"slug\" = ? and u.\"username\" = ?",
            String.class,
            this.team,
            username)
        .stream()
        .findFirst()
        .orElse(null);
  }

  /** The details of the system's {@code action} events on the test's team about {@code member}. */
  private List<String> memberEvents(final String action, final String member) {
    this.entityManager.flush();
    return this.jdbcTemplate.queryForList(
        "select \"details\" from \"audit_event\" where \"action\" = ? and \"target_name\" = ?"
            + " and \"actor_type\" = 'SYSTEM' and \"details\" like ?",
        String.class,
        action,
        this.team,
        "%\"member\":\"" + member + "\"%");
  }

  private List<String> userUpdates(final String username) {
    this.entityManager.flush();
    return this.jdbcTemplate.queryForList(
        "select \"details\" from \"audit_event\" where \"action\" = 'user.update'"
            + " and \"target_name\" = ? and \"actor_type\" = 'SYSTEM'",
        String.class,
        username);
  }

  private List<String> ruleEvents(final String action) {
    this.entityManager.flush();
    return this.jdbcTemplate.queryForList(
        "select \"details\" from \"audit_event\" where \"action\" = ? and \"target_name\" = 'sso'",
        String.class,
        action);
  }

  private static String quoted(final @Nullable String value) {
    return value == null ? "null" : "\"" + value + "\"";
  }

  private static String param(final @Nullable String location, final String name) {
    assertThat(location).isNotNull();
    final var value =
        UriComponentsBuilder.fromUri(URI.create(location)).build().getQueryParams().getFirst(name);
    assertThat(value).as(name).isNotNull();
    return value;
  }
}
