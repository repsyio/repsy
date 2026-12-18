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
import static org.assertj.core.api.Assertions.within;
import static org.springframework.http.HttpHeaders.AUTHORIZATION;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.repsy.os.AbstractIT;
import io.repsy.os.generated.model.AccessTokenForm;
import io.repsy.os.generated.model.SsoProtocol;
import io.repsy.os.shared.sso.entities.SsoConnection;
import io.repsy.os.shared.sso.repositories.SsoConnectionRepository;
import io.repsy.os.shared.token.dtos.TokenScope;
import io.repsy.os.shared.token.services.PersonalAccessTokenService;
import io.repsy.os.shared.user.entities.User;
import io.repsy.os.shared.user.entities.UserRole;
import io.repsy.protocols.shared.repo.dtos.RepoType;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.EnumSet;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;

/**
 * Require SSO (RPS-2933): a user that the connection manages may not use its password while the
 * connection requires SSO, on the panel and on every protocol; its tokens keep working, and an
 * ADMIN with a password is never held to it.
 */
@DisplayName("SSO enforcement: require SSO and the break-glass admin (RPS-2933)")
class SsoEnforcementIT extends AbstractIT {

  private static final String LOGIN = "/api/auth/login";

  @Autowired private SsoConnectionRepository connectionRepository;
  @Autowired private PersonalAccessTokenService tokenService;

  private SsoConnection connection;
  private User managed;

  @BeforeEach
  void setUpConnection() {
    final var created = new SsoConnection();
    created.setProtocol(SsoProtocol.OIDC);
    created.setEnabled(true);
    created.setRequireSso(true);
    created.setIssuer("https://idp.example.com");
    created.setClientId("repsy");
    this.connection = this.connectionRepository.saveAndFlush(created);

    // A user linked to SSO keeps the password it had: the one that must not be used.
    this.managed = this.manage(this.createUser(uniqueUsername("managed"), UserRole.USER));
  }

  private User manage(final User user) {
    user.setSsoConnectionId(this.connection.getId());
    return this.userRepository.saveAndFlush(user);
  }

  private ResultActions login(final String username, final String password) throws Exception {
    return this.perform(
        post(LOGIN)
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"username\":\"%s\",\"password\":\"%s\"}".formatted(username, password)));
  }

  private int protocolStatus(final String path, final String authorization) throws Exception {
    return this.mockMvc
        .perform(get(path).header(AUTHORIZATION, authorization).with(protocolPort()))
        .andReturn()
        .getResponse()
        .getStatus();
  }

  private String patSecret(final User user) {
    return this.tokenService
        .createToken(
            user.getId(),
            AccessTokenForm.builder().name("ci").scopes(EnumSet.of(TokenScope.REPO_READ)).build())
        .getToken();
  }

  private List<String> auditActions(final String action) {
    this.entityManager.flush();
    return this.entityManager
        .createQuery("select e.action from AuditEvent e where e.action = :action", String.class)
        .setParameter("action", action)
        .getResultList();
  }

  @Test
  @DisplayName("the password login of a managed user is 403 ssoRequired, a wrong one stays 401")
  void passwordLoginIsRefused() throws Exception {
    this.login(this.managed.getUsername(), VALID_PASSWORD)
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.code").value("ssoRequired"));

    this.login(this.managed.getUsername(), "Wrong-Pwd1!")
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.code").value("invalidCredentials"));

    this.login(uniqueUsername("nobody"), "Wrong-Pwd1!")
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.code").value("invalidCredentials"));
  }

  @Test
  @DisplayName("an ADMIN with a password is never held to SSO")
  void localAdminSignsIn() throws Exception {
    final var admin = this.manage(this.createUser(uniqueUsername("admin"), UserRole.ADMIN));

    this.login(admin.getUsername(), VALID_PASSWORD).andExpect(status().isOk());
  }

  @Test
  @DisplayName("without require SSO, or with the connection off, the password works")
  void passwordWorksWhenNotRequired() throws Exception {
    this.connection.setRequireSso(false);
    this.connectionRepository.saveAndFlush(this.connection);

    this.login(this.managed.getUsername(), VALID_PASSWORD).andExpect(status().isOk());

    this.connection.setRequireSso(true);
    this.connection.setEnabled(false);
    this.connectionRepository.saveAndFlush(this.connection);

    this.login(this.managed.getUsername(), VALID_PASSWORD).andExpect(status().isOk());
  }

  @Test
  @DisplayName("the Basic password of a managed user is 403 on Maven, npm and Docker")
  void basicPasswordIsRefusedOnProtocols() throws Exception {
    final var basic = basicAuth(this.managed.getUsername(), VALID_PASSWORD);
    final var maven = this.seedRepo(RepoType.MAVEN, uniqueRepoName("sso"), true, null).getName();
    final var npm = this.seedRepo(RepoType.NPM, uniqueRepoName("sso"), true, null).getName();

    assertThat(this.protocolStatus("/" + maven + "/com/example/lib/1.0/lib-1.0.pom", basic))
        .isEqualTo(403);
    assertThat(this.protocolStatus("/" + npm + "/some-package", basic)).isEqualTo(403);
    assertThat(this.protocolStatus("/v2/token", basic)).isEqualTo(403);
  }

  @Test
  @DisplayName("the same Basic password works once the user is no longer held to SSO")
  void basicPasswordWorksWhenNotRequired() throws Exception {
    final var basic = basicAuth(this.managed.getUsername(), VALID_PASSWORD);
    this.connection.setRequireSso(false);
    this.connectionRepository.saveAndFlush(this.connection);

    assertThat(this.protocolStatus("/v2/token", basic)).isEqualTo(200);
  }

  @Test
  @DisplayName("a personal access token of a managed user keeps working on the protocols")
  void personalAccessTokenStillWorks() throws Exception {
    final var maven = this.seedRepo(RepoType.MAVEN, uniqueRepoName("sso"), true, null).getName();
    final var basic = basicAuth(this.managed.getUsername(), this.patSecret(this.managed));

    assertThat(this.protocolStatus("/" + maven + "/com/example/lib/1.0/lib-1.0.pom", basic))
        .isEqualTo(404);
  }

  @Test
  @DisplayName("a managed user cannot change its password, and an admin cannot reset it")
  void passwordChangeAndResetAreRefused() throws Exception {
    this.perform(
            patch("/api/profile/password")
                .header(AUTHORIZATION, this.bearerTokenFor(this.managed))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"password\":\"New-Passw0rd!\"}"))
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.code").value("ssoRequired"));

    this.perform(
            post("/api/users/{userId}/actions/reset-password", this.managed.getId())
                .header(AUTHORIZATION, this.adminBearerToken()))
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.code").value("ssoRequired"));
  }

  @Test
  @DisplayName("a token of a managed user lasts 90 days at most")
  void tokensOfManagedUsersAreCapped() throws Exception {
    final var token = this.patSecret(this.managed);
    final var created = this.tokenService.findByToken(token).orElseThrow();

    assertThat(created.expirationDate())
        .isCloseTo(Instant.now().plus(Duration.ofDays(90)), within(5, ChronoUnit.MINUTES));

    final var tooLate = Instant.now().plus(Duration.ofDays(120)).truncatedTo(ChronoUnit.SECONDS);

    this.perform(
            post("/api/profile/access-tokens")
                .header(AUTHORIZATION, this.bearerTokenFor(this.managed))
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    "{\"name\":\"late\",\"scopes\":[\"repo:read\"],\"expirationDate\":\"%s\"}"
                        .formatted(tooLate)))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("accessTokenExpirationTooLate"));
  }

  @Test
  @DisplayName("requiring SSO without an ADMIN with a password is 409 ssoLastLocalAdmin")
  void requireSsoNeedsALocalAdmin() throws Exception {
    final var seeded = this.seededAdminAsLastAdmin();
    seeded.setHash(null);
    this.userRepository.saveAndFlush(seeded);

    this.perform(
            put("/api/sso/connection")
                .header(AUTHORIZATION, this.bearerTokenFor(seeded))
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    """
                    {"protocol":"OIDC","enabled":true,"requireSso":true,
                      "issuer":"https://idp.example.com","clientId":"repsy","clientSecret":"s"}
                    """))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("ssoLastLocalAdmin"));
  }

  @Test
  @DisplayName("switching require SSO records sso.enforcement.change")
  void enforcementChangeIsAudited() throws Exception {
    this.perform(
            put("/api/sso/connection")
                .header(AUTHORIZATION, this.adminBearerToken())
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    """
                    {"protocol":"OIDC","enabled":true,"requireSso":false,
                      "issuer":"https://idp.example.com","clientId":"repsy","clientSecret":"s"}
                    """))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.requireSso").value(false));

    assertThat(this.auditActions("sso.enforcement.change")).hasSize(1);
  }
}
