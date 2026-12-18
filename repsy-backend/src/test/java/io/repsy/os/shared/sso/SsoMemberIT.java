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
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.http.HttpHeaders.AUTHORIZATION;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.repsy.libs.sso.SsoClaims;
import io.repsy.os.AbstractIT;
import io.repsy.os.generated.model.AccessTokenForm;
import io.repsy.os.generated.model.SsoProtocol;
import io.repsy.os.shared.sso.dtos.SsoLoginException;
import io.repsy.os.shared.sso.entities.SsoConnection;
import io.repsy.os.shared.sso.entities.SsoIdentity;
import io.repsy.os.shared.sso.repositories.SsoConnectionRepository;
import io.repsy.os.shared.sso.repositories.SsoIdentityRepository;
import io.repsy.os.shared.sso.services.SsoLoginTxService;
import io.repsy.os.shared.token.dtos.TokenScope;
import io.repsy.os.shared.token.repositories.PersonalAccessTokenRepository;
import io.repsy.os.shared.token.services.PersonalAccessTokenService;
import io.repsy.os.shared.user.entities.User;
import io.repsy.os.shared.user.entities.UserRole;
import java.time.Instant;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;

/**
 * Suspend, reactivate and release a user that the SSO connection manages, and the last ADMIN with a
 * password (RPS-2933).
 */
@DisplayName("SSO members: suspend, reactivate, release, last local admin (RPS-2933)")
class SsoMemberIT extends AbstractIT {

  private static final String ACTIONS = "/api/users/{userId}/actions/";

  @Autowired private SsoConnectionRepository connectionRepository;
  @Autowired private SsoIdentityRepository identityRepository;
  @Autowired private SsoLoginTxService loginTxService;
  @Autowired private PersonalAccessTokenService tokenService;
  @Autowired private PersonalAccessTokenRepository tokenRepository;

  private SsoConnection connection;
  private User managed;
  private String admin;

  @BeforeEach
  void setUp() {
    final var created = new SsoConnection();
    created.setProtocol(SsoProtocol.OIDC);
    created.setEnabled(true);
    created.setIssuer("https://idp.example.com");
    created.setClientId("repsy");
    this.connection = this.connectionRepository.saveAndFlush(created);

    this.managed = this.createUser(uniqueUsername("managed"), UserRole.USER);
    this.managed.setSsoConnectionId(this.connection.getId());
    this.managed = this.userRepository.saveAndFlush(this.managed);
    this.admin = this.adminBearerToken();
  }

  private ResultActions action(final String verb, final User user, final String bearer)
      throws Exception {
    return this.perform(post(ACTIONS + verb, user.getId()).header(AUTHORIZATION, bearer));
  }

  private ResultActions login(final User user) throws Exception {
    return this.perform(
        post("/api/auth/login")
            .contentType(MediaType.APPLICATION_JSON)
            .content(
                "{\"username\":\"%s\",\"password\":\"%s\"}"
                    .formatted(user.getUsername(), VALID_PASSWORD)));
  }

  private User reload(final User user) {
    this.entityManager.flush();
    this.entityManager.clear();
    return this.userRepository.findById(user.getId()).orElseThrow();
  }

  private List<String> auditActions(final User user) {
    this.entityManager.flush();
    return this.entityManager
        .createQuery(
            "select e.action from AuditEvent e where e.targetName = :name"
                + " and e.action like 'sso.member.%' order by e.createdAt, e.id",
            String.class)
        .setParameter("name", user.getUsername())
        .getResultList();
  }

  private void identityFor(final User user, final String subject) {
    final var identity = new SsoIdentity();
    identity.setConnectionId(this.connection.getId());
    identity.setSubject(subject);
    identity.setUserId(user.getId());
    identity.setEmail("person@example.com");
    identity.setCreatedAt(Instant.now());
    identity.setLastLoginAt(Instant.now());
    this.identityRepository.saveAndFlush(identity);
  }

  @Test
  @DisplayName("a suspension ends the sessions, revokes every token and refuses the next sign-in")
  void suspendEndsEverything() throws Exception {
    final var form =
        AccessTokenForm.builder().name("ci").scopes(EnumSet.of(TokenScope.REPO_READ)).build();
    this.tokenService.createToken(this.managed.getId(), form);
    this.tokenService.createTemporaryToken(
        this.managed.getId(), Set.of(TokenScope.REPO_READ), false);
    final var version = this.managed.getTokenVersion();

    this.action("suspend", this.managed, this.admin)
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.ssoManaged").value(true))
        .andExpect(jsonPath("$.suspendedAt").isNotEmpty());

    final var suspended = this.reload(this.managed);

    assertThat(suspended.getSuspendedAt()).isNotNull();
    assertThat(suspended.getTokenVersion()).isGreaterThan(version);
    assertThat(this.tokenRepository.countByUserId(this.managed.getId())).isZero();

    this.login(this.managed)
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.code").value("ssoAccountSuspended"));

    this.identityFor(suspended, "sub-suspended");
    final var claims =
        new SsoClaims("sub-suspended", "person@example.com", null, List.of(), "person");

    assertThatThrownBy(() -> this.loginTxService.signIn(this.connection, claims))
        .isInstanceOfSatisfying(
            SsoLoginException.class, e -> assertThat(e.code()).isEqualTo("ssoAccountSuspended"));

    // A second suspension changes nothing and records nothing.
    this.action("suspend", this.managed, this.admin).andExpect(status().isOk());
    assertThat(this.auditActions(this.managed)).containsExactly("sso.member.suspend");
  }

  @Test
  @DisplayName("a reactivated user signs in again")
  void reactivateLetsTheUserIn() throws Exception {
    this.action("suspend", this.managed, this.admin).andExpect(status().isOk());

    this.action("reactivate", this.managed, this.admin)
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.suspendedAt").isEmpty());

    this.login(this.managed).andExpect(status().isOk());
    assertThat(this.auditActions(this.managed))
        .containsExactly("sso.member.suspend", "sso.member.reactivate");
  }

  @Test
  @DisplayName("a released user is local again: its password can be reset under require SSO")
  void releaseMakesTheUserLocal() throws Exception {
    this.connection.setRequireSso(true);
    this.connectionRepository.saveAndFlush(this.connection);

    this.action("release", this.managed, this.admin)
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.ssoManaged").value(false));

    assertThat(this.reload(this.managed).getSsoConnectionId()).isNull();

    this.perform(
            post(ACTIONS + "reset-password", this.managed.getId())
                .header(AUTHORIZATION, this.admin))
        .andExpect(status().isOk());

    this.action("release", this.managed, this.admin)
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("ssoMemberNotManaged"));
    assertThat(this.auditActions(this.managed)).containsExactly("sso.member.release");
  }

  @Test
  @DisplayName("a local user and an ADMIN with a password cannot be suspended")
  void onlyManagedUsersAreSuspended() throws Exception {
    final var local = this.createUser(uniqueUsername("local"), UserRole.USER);
    final var localAdmin = this.createUser(uniqueUsername("admin"), UserRole.ADMIN);
    localAdmin.setSsoConnectionId(this.connection.getId());
    this.userRepository.saveAndFlush(localAdmin);

    for (final var user : List.of(local, localAdmin)) {
      this.action("suspend", user, this.admin)
          .andExpect(status().isConflict())
          .andExpect(jsonPath("$.code").value("ssoMemberNotManaged"));
    }
  }

  @Test
  @DisplayName("a USER cannot suspend, reactivate or release")
  void onlyAnAdminActs() throws Exception {
    final var user = this.userBearerToken();

    for (final var verb : List.of("suspend", "reactivate", "release")) {
      this.action(verb, this.managed, user).andExpect(status().isForbidden());
    }
  }

  @Test
  @DisplayName("the last ADMIN with a password can be neither deleted nor demoted")
  void lastLocalAdminStays() throws Exception {
    final var seeded = this.seededAdminAsLastAdmin();
    final var ssoAdmin = this.createUser(uniqueUsername("ssoadmin"), UserRole.ADMIN);
    ssoAdmin.setHash(null);
    ssoAdmin.setSsoConnectionId(this.connection.getId());
    this.userRepository.saveAndFlush(ssoAdmin);
    final var bearer = this.bearerTokenFor(ssoAdmin);

    this.perform(delete("/api/users/{userId}", seeded.getId()).header(AUTHORIZATION, bearer))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("ssoLastLocalAdmin"));

    this.perform(
            put("/api/users/{userId}", seeded.getId())
                .header(AUTHORIZATION, bearer)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"username\":\"%s\",\"role\":\"USER\"}".formatted(seeded.getUsername())))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("ssoLastLocalAdmin"));
  }

  @Test
  @DisplayName("an unknown user is 404")
  void unknownUser() throws Exception {
    final var nobody = new User();
    nobody.setId(java.util.UUID.randomUUID());

    this.action("suspend", nobody, this.admin).andExpect(status().isNotFound());
  }
}
