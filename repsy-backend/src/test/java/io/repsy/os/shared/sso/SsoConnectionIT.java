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
import static org.hamcrest.Matchers.contains;
import static org.springframework.http.HttpHeaders.AUTHORIZATION;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.repsy.os.AbstractIT;
import io.repsy.os.generated.model.AccessTokenForm;
import io.repsy.os.shared.crypto.SecretCipherService;
import io.repsy.os.shared.token.dtos.TokenScope;
import io.repsy.os.shared.token.services.PersonalAccessTokenService;
import java.util.EnumSet;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/**
 * The SSO connection of the instance (RPS-2930): an ADMIN with a login sets it up, changes and
 * deletes it; a USER and every personal access token get 403. The client secret is stored encrypted
 * and never returned, and every change is in the audit log.
 */
@DisplayName("SsoConnectionController /api/sso/connection")
class SsoConnectionIT extends AbstractIT {

  private static final String CONNECTION = "/api/sso/connection";

  private static final String OIDC =
      """
      {"protocol":"OIDC","enabled":true,"issuer":"https://idp.example.com",
        "clientId":"repsy","clientSecret":"s3cret","scopes":"openid email",
        "allowedDomains":[" Example.COM ","example.com","corp.example.org"]}
      """;

  @Autowired private PersonalAccessTokenService tokenService;
  @Autowired private SecretCipherService cipherService;

  private ResultActions asAdmin(final MockHttpServletRequestBuilder request) throws Exception {
    return this.perform(request.header(AUTHORIZATION, this.adminBearerToken()));
  }

  private ResultActions save(final String body) throws Exception {
    return this.asAdmin(put(CONNECTION).contentType(MediaType.APPLICATION_JSON).content(body));
  }

  /** The stored client secret, as the database holds it. */
  private String storedSecret() {
    this.entityManager.flush();
    return this.jdbcTemplate.queryForObject(
        "select \"client_secret\" from \"sso_connection\"", String.class);
  }

  /** The actions recorded on the connection, oldest first. */
  private List<String> auditActions() {
    this.entityManager.flush();
    return this.entityManager
        .createQuery(
            "select e.action from AuditEvent e where e.targetType = 'sso-connection'"
                + " and e.action like 'sso.connection.%'"
                + " order by e.createdAt, e.id",
            String.class)
        .getResultList();
  }

  @Test
  @DisplayName("an admin sets up an OIDC connection: 201, the secret encrypted and never returned")
  void setsUpAnOidcConnection() throws Exception {
    this.asAdmin(get(CONNECTION))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("ssoConnectionNotFound"));

    this.save(OIDC)
        .andExpect(status().isCreated())
        .andExpect(header().string("Location", CONNECTION))
        .andExpect(jsonPath("$.protocol").value("OIDC"))
        .andExpect(jsonPath("$.enabled").value(true))
        .andExpect(jsonPath("$.requireSso").value(false))
        .andExpect(jsonPath("$.issuer").value("https://idp.example.com"))
        .andExpect(jsonPath("$.clientSecretSet").value(true))
        .andExpect(jsonPath("$.clientSecret").doesNotExist())
        .andExpect(jsonPath("$.allowedDomains", contains("example.com", "corp.example.org")));

    final var stored = this.storedSecret();

    assertThat(stored).startsWith("v1:sso:").doesNotContain("s3cret");
    assertThat(this.cipherService.decrypt(stored)).isEqualTo("s3cret");

    this.asAdmin(get(CONNECTION))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.clientId").value("repsy"))
        .andExpect(jsonPath("$.clientSecret").doesNotExist());

    assertThat(this.auditActions()).containsExactly("sso.connection.create");
  }

  @Test
  @DisplayName("a change without a secret keeps the stored one and answers 200")
  void aChangeKeepsTheSecret() throws Exception {
    this.save(OIDC).andExpect(status().isCreated());
    final var stored = this.storedSecret();

    this.save(
            """
            {"protocol":"OIDC","enabled":false,"requireSso":true,
              "issuer":"https://idp.example.com","clientId":"repsy-2"}
            """)
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.enabled").value(false))
        .andExpect(jsonPath("$.requireSso").value(true))
        .andExpect(jsonPath("$.clientId").value("repsy-2"))
        .andExpect(jsonPath("$.clientSecretSet").value(true))
        .andExpect(jsonPath("$.allowedDomains").isEmpty());

    assertThat(this.storedSecret()).isEqualTo(stored);
    assertThat(this.auditActions())
        .containsExactly("sso.connection.create", "sso.connection.update");
  }

  @Test
  @DisplayName("an admin deletes the connection: 204, then 404")
  void deletesTheConnection() throws Exception {
    this.save(OIDC).andExpect(status().isCreated());

    this.asAdmin(delete(CONNECTION)).andExpect(status().isNoContent());
    this.asAdmin(get(CONNECTION)).andExpect(status().isNotFound());
    this.asAdmin(delete(CONNECTION))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("ssoConnectionNotFound"));

    assertThat(this.auditActions())
        .containsExactly("sso.connection.create", "sso.connection.delete");
  }

  @Test
  @DisplayName("a user gets 403 on every route")
  void userIsRefused() throws Exception {
    final var user = this.userBearerToken();

    this.perform(get(CONNECTION).header(AUTHORIZATION, user)).andExpect(status().isForbidden());
    this.perform(
            put(CONNECTION)
                .header(AUTHORIZATION, user)
                .contentType(MediaType.APPLICATION_JSON)
                .content(OIDC))
        .andExpect(status().isForbidden());
    this.perform(delete(CONNECTION).header(AUTHORIZATION, user)).andExpect(status().isForbidden());
  }

  @Test
  @DisplayName("an admin's personal access token gets 403 whatever its scopes")
  void personalAccessTokenIsRefused() throws Exception {
    final var created =
        this.tokenService.createToken(
            this.seededAdmin().getId(),
            AccessTokenForm.builder().name("sso").scopes(EnumSet.allOf(TokenScope.class)).build());
    final var token = "Bearer " + created.getToken();

    this.perform(get(CONNECTION).header(AUTHORIZATION, token))
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.code").value("accessDenied"));
    this.perform(
            put(CONNECTION)
                .header(AUTHORIZATION, token)
                .contentType(MediaType.APPLICATION_JSON)
                .content(OIDC))
        .andExpect(status().isForbidden());
    this.perform(delete(CONNECTION).header(AUTHORIZATION, token)).andExpect(status().isForbidden());
    this.perform(get(CONNECTION).header(AUTHORIZATION, "Bearer rut-unknown"))
        .andExpect(status().isUnauthorized());
  }

  @Test
  @DisplayName("without a credential it is 401")
  void anonymousIsUnauthorized() throws Exception {
    this.perform(get(CONNECTION)).andExpect(status().isUnauthorized());
  }

  @Test
  @DisplayName("a malformed domain, an http issuer or a missing secret is 400 validationError")
  void refusesInvalidFields() throws Exception {
    this.save(OIDC.replace("corp.example.org", "not a domain"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("validationError"));
    this.save(OIDC.replace("https://idp", "http://idp"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("validationError"));
    this.save(OIDC.replace("\"clientSecret\":\"s3cret\",", ""))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("validationError"));
    this.asAdmin(get(CONNECTION)).andExpect(status().isNotFound());
  }

  @Test
  @DisplayName("an http issuer is taken for a host of SSO_HTTP_ALLOWED_HOSTS only (RPS-2940)")
  void httpIssuerOfAnAllowedHost() throws Exception {
    // AbstractIT allows 127.0.0.1, the address of the test identity providers.
    this.save(OIDC.replace("https://idp.example.com", "http://idp.example.com:8380/realms/x"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("validationError"));
    this.asAdmin(get(CONNECTION)).andExpect(status().isNotFound());

    this.save(OIDC.replace("https://idp.example.com", "http://127.0.0.1:8380/realms/x"))
        .andExpect(status().isCreated())
        .andExpect(jsonPath("$.issuer").value("http://127.0.0.1:8380/realms/x"));
  }
}
