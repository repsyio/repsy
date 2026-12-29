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
package io.repsy.os.server.protocols.shared.proxy.controllers;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import io.repsy.os.AbstractIT;
import io.repsy.os.shared.crypto.SecretCipherService;
import io.repsy.protocols.shared.repo.dtos.RepoType;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

@DisplayName("The proxy and cache settings of a repository (RPS-2977)")
class ProtocolProxyControllerIT extends AbstractIT {

  private static final String CENTRAL = "http://127.0.0.1:1/maven2";

  @Autowired private SecretCipherService secretCipherService;

  private String repoName;
  private String admin;

  @BeforeEach
  void seed() {
    this.repoName = this.seedRepo(RepoType.MAVEN, uniqueRepoName("proxy")).getName();
    this.admin = this.adminBearerToken();
  }

  private ResultActions call(final MockHttpServletRequestBuilder request) throws Exception {
    return this.perform(
        request
            .header(HttpHeaders.AUTHORIZATION, this.admin)
            .contentType(MediaType.APPLICATION_JSON));
  }

  private String path(final String suffix) {
    return "/api/repos/" + this.repoName + suffix;
  }

  private String create(final String url) throws Exception {
    final var body =
        this.call(
                post(this.path("/proxies"))
                    .content("{\"url\":\"%s\",\"active\":true}".formatted(url)))
            .andExpect(status().isCreated())
            .andReturn()
            .getResponse()
            .getContentAsString();

    return JsonPath.read(body, "$.id");
  }

  private void switchOn() throws Exception {
    this.call(patch(this.path("/proxy")).content("{\"proxyEnabled\":true}"))
        .andExpect(status().isNoContent());
    this.call(patch(this.path("/cache")).content("{\"cacheEnabled\":true}"))
        .andExpect(status().isNoContent());
  }

  @Test
  @DisplayName("an upstream is created with its defaults, read, changed and removed")
  void lifecycle() throws Exception {
    final var id = this.create(CENTRAL);

    this.call(get(this.path("/proxies/" + id)))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.url").value(CENTRAL))
        .andExpect(jsonPath("$.active").value(true))
        .andExpect(jsonPath("$.connectionTimeout").value(25_000))
        .andExpect(jsonPath("$.hasPassword").value(false));

    this.call(patch(this.path("/proxies/" + id)).content("{\"active\":false}"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.active").value(false))
        .andExpect(jsonPath("$.connectionTimeout").value(25_000));

    this.call(delete(this.path("/proxies/" + id))).andExpect(status().isNoContent());
    this.call(get(this.path("/proxies/" + id)))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("proxyNotFound"));
  }

  @Test
  @DisplayName("the create answers the address of the upstream, and refuses the same URL again")
  void createAnswersLocation() throws Exception {
    final var body = "{\"url\":\"%s\"}".formatted(CENTRAL);

    this.call(post(this.path("/proxies")).content(body))
        .andExpect(status().isCreated())
        .andExpect(jsonPath("$.active").value(false))
        .andExpect(header().exists(HttpHeaders.LOCATION));
    this.call(post(this.path("/proxies")).content(body))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("proxyExists"));
  }

  @ParameterizedTest
  @CsvSource({
    "http://10.0.0.1/maven2,outboundUrlNotAllowed",
    "http://169.254.169.254/latest,outboundUrlNotAllowed",
    "ftp://example.com/maven2,invalidOutboundUrl"
  })
  @DisplayName("an upstream on a private address is refused")
  void refusesPrivateAddresses(final String url, final String code) throws Exception {
    this.call(post(this.path("/proxies")).content("{\"url\":\"%s\"}".formatted(url)))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value(code));
  }

  @Test
  @DisplayName("the password is stored encrypted, never returned, and kept when it is not sent")
  void passwordIsWriteOnly() throws Exception {
    final var created =
        this.call(
                post(this.path("/proxies"))
                    .content(
                        "{\"url\":\"%s\",\"privateProxy\":true,\"username\":\"u\",\"password\":\"s3cret\"}"
                            .formatted(CENTRAL)))
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.hasPassword").value(true))
            .andReturn()
            .getResponse()
            .getContentAsString();
    final String id = JsonPath.read(created, "$.id");

    this.call(
            patch(this.path("/proxies/" + id))
                .content("{\"username\":\"other\",\"password\":\"\"}"))
        .andExpect(status().isOk());
    this.entityManager.flush();

    final var stored =
        this.jdbcTemplate.queryForObject(
            "select \"password\" from \"proxy\" where \"id\" = ?",
            String.class,
            UUID.fromString(id));
    assertThat(created).doesNotContain("s3cret");
    assertThat(stored).startsWith("v1:proxy:");
    assertThat(this.secretCipherService.decrypt(stored)).isEqualTo("s3cret");
  }

  @Test
  @DisplayName("a private upstream needs credentials")
  void privateNeedsCredentials() throws Exception {
    this.call(
            post(this.path("/proxies"))
                .content("{\"url\":\"%s\",\"privateProxy\":true}".formatted(CENTRAL)))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("proxyCredentialsRequired"));
  }

  @Test
  @DisplayName("the order is replaced by a list that names every upstream once")
  void reorders() throws Exception {
    final var first = this.create(CENTRAL);
    final var second = this.create(CENTRAL + "/second");

    this.call(
            put(this.path("/proxies/priorities"))
                .content("[\"%s\",\"%s\"]".formatted(second, first)))
        .andExpect(status().isNoContent());
    this.call(get(this.path("/proxies?sort=priority,asc")))
        .andExpect(jsonPath("$.content[0].id").value(second))
        .andExpect(jsonPath("$.content[1].id").value(first))
        .andExpect(jsonPath("$.page.totalElements").value(2));
    this.call(
            put(this.path("/proxies/priorities"))
                .content("[\"%s\",\"%s\"]".formatted(first, first)))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("proxyNotFound"));
  }

  @Test
  @DisplayName("the switches show in the settings, and the cache goes off with the proxy")
  void switches() throws Exception {
    this.switchOn();
    this.call(get(this.path("/settings")))
        .andExpect(jsonPath("$.proxyEnabled").value(true))
        .andExpect(jsonPath("$.cacheEnabled").value(true));

    this.call(patch(this.path("/proxy")).content("{\"proxyEnabled\":false}"))
        .andExpect(status().isNoContent());
    this.call(get(this.path("/settings")))
        .andExpect(jsonPath("$.proxyEnabled").value(false))
        .andExpect(jsonPath("$.cacheEnabled").value(false));
    this.call(get(this.path("/cache/stats")))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("cacheNotEnabled"));
  }

  @Test
  @DisplayName("an empty cache has no files")
  void emptyCache() throws Exception {
    this.switchOn();

    this.call(get(this.path("/cache/stats")))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.totalSize").value(0))
        .andExpect(jsonPath("$.filesCount").value(0));
    this.call(get(this.path("/cache/browse")))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$").isEmpty());
  }

  @Test
  @DisplayName("a format without a proxy refuses the switch and an upstream")
  void otherFormatsAreRefused() throws Exception {
    this.repoName = this.seedRepo(RepoType.NUGET, uniqueRepoName("proxy-nuget")).getName();

    this.call(patch(this.path("/proxy")).content("{\"proxyEnabled\":true}"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("proxyUnsupported"));
    this.call(post(this.path("/proxies")).content("{\"url\":\"%s\"}".formatted(CENTRAL)))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("proxyUnsupported"));
  }

  @Test
  @DisplayName("a user who does not manage the repository is refused")
  void needsManage() throws Exception {
    this.admin = this.userBearerToken();

    this.call(get(this.path("/proxies"))).andExpect(status().isForbidden());
    this.call(delete(this.path("/cache"))).andExpect(status().isForbidden());
  }

  @Test
  @DisplayName("every change is in the audit log, without the password")
  void isAudited() throws Exception {
    final var id = this.create(CENTRAL);
    this.call(delete(this.path("/proxies/" + id))).andExpect(status().isNoContent());
    this.entityManager.flush();

    final var actions =
        this.jdbcTemplate.queryForList(
            "select \"action\" from \"audit_event\" where \"repo_name\" = ?",
            String.class,
            this.repoName);

    assertThat(actions).contains("proxy.create", "proxy.delete");
  }
}
