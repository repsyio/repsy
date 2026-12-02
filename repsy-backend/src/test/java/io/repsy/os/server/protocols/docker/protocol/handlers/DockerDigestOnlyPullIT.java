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
package io.repsy.os.server.protocols.docker.protocol.handlers;

import static io.repsy.os.server.protocols.docker.protocol.handlers.DockerWire.bytes;
import static io.repsy.os.server.protocols.docker.protocol.handlers.DockerWire.sha256;
import static io.repsy.os.server.shared.http.BareBodyAssertions.expectNoContent;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.http.HttpHeaders.AUTHORIZATION;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.head;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

import com.jayway.jsonpath.JsonPath;
import io.repsy.os.AbstractIT;
import io.repsy.os.shared.auth.utils.AuthUtils;
import io.repsy.os.shared.repo.entities.Repo;
import io.repsy.os.shared.usage.services.UsageUpdateService;
import io.repsy.protocols.shared.repo.dtos.RepoType;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.web.context.WebApplicationContext;

/**
 * RPS-2784: a Docker repo that serves manifests by digest only refuses a pull and a HEAD by tag
 * with 403 {@code DENIED}, and keeps serving the same manifest by its digest. Pushes, the tag list
 * and a repo with the setting off are unaffected.
 */
@DisplayName("Docker digest-only pull (RPS-2784)")
class DockerDigestOnlyPullIT extends AbstractIT {

  private static final String IMAGE = "app";
  private static final String TAG = "v1";

  @Autowired private WebApplicationContext webApplicationContext;
  @MockitoBean private UsageUpdateService usageUpdateService;

  private DockerWire wire;

  @BeforeEach
  void setUpWire() {
    this.wire =
        new DockerWire(
            this.mockMvc,
            this.webApplicationContext,
            protocolPort(),
            this.adminProtocolBearerToken());
  }

  /** A Docker repo with {@code TAG} pushed, and the digest of that manifest. */
  private record Pushed(Repo repo, String digest) {}

  private Pushed pushedRepo() throws Exception {
    final var repo = this.seedRepo(RepoType.DOCKER, uniqueRepoName("docker"));
    this.wire.pushBlobsOf(repo, IMAGE, "layer");
    final var manifest = DockerWire.imageManifest("layer");
    final var response = this.wire.putImage(repo, IMAGE, TAG, manifest);
    assertThat(response.getStatus()).as(response.getContentAsString()).isEqualTo(201);

    return new Pushed(repo, sha256(bytes(manifest)));
  }

  private Repo withDigestOnlyPull(final Repo repo, final boolean digestOnlyPull) throws Exception {
    expectNoContent(
        this.perform(
            put("/api/repos/" + repo.getName() + "/settings")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"digestOnlyPull\":" + digestOnlyPull + "}")
                .header(AUTHORIZATION, this.adminBearerToken())));

    return this.reloadRepo(repo.getName());
  }

  @Test
  @DisplayName("a pull by tag is refused with DENIED and dockerPullByTagDisabled")
  void pullByTagIsRefused() throws Exception {
    final var repo = this.withDigestOnlyPull(this.pushedRepo().repo(), true);

    final var refused = this.wire.getManifest(repo, IMAGE, TAG);

    assertThat(refused.getStatus()).as(refused.getContentAsString()).isEqualTo(403);
    assertThat(JsonPath.<String>read(refused.getContentAsString(), "$.errors[0].code"))
        .isEqualTo("DENIED");
    assertThat(JsonPath.<String>read(refused.getContentAsString(), "$.errors[0].detail"))
        .isEqualTo("dockerPullByTagDisabled");
  }

  /** A token from {@code /v2/token} for {@code actions} on the image, as a Docker client asks. */
  private String dockerToken(final Repo repo, final String actions) throws Exception {
    final var response =
        this.send(
            post("/v2/token")
                .header(AUTHORIZATION, basicAuth(SEEDED_ADMIN_USERNAME, SEEDED_ADMIN_PASSWORD))
                .param("scope", "repository:%s/%s:%s".formatted(repo.getName(), IMAGE, actions)));

    assertThat(response.getStatus()).as(response.getContentAsString()).isEqualTo(200);

    return AuthUtils.AUTH_BEARER + JsonPath.<String>read(response.getContentAsString(), "$.token");
  }

  private MockHttpServletResponse manifest(
      final MockHttpServletRequestBuilder request, final String token) throws Exception {
    return this.send(request.header(AUTHORIZATION, token));
  }

  private MockHttpServletResponse send(final MockHttpServletRequestBuilder request)
      throws Exception {
    return this.mockMvc.perform(request.with(protocolPort())).andReturn().getResponse();
  }

  private static String manifestPath(final Repo repo, final String reference) {
    return "/v2/%s/%s/manifests/%s".formatted(repo.getName(), IMAGE, reference);
  }

  @Test
  @DisplayName("a HEAD by tag with a push token is answered, as containerd checks before a push")
  void headByTagOfPusherIsAnswered() throws Exception {
    final var pushed = this.pushedRepo();
    final var repo = this.withDigestOnlyPull(pushed.repo(), true);
    final var token = this.dockerToken(repo, "pull,push");

    final var existing = this.manifest(head(manifestPath(repo, TAG)), token);
    assertThat(existing.getStatus()).isEqualTo(200);
    assertThat(existing.getHeader("Docker-Content-Digest")).isEqualTo(pushed.digest());

    assertThat(this.manifest(head(manifestPath(repo, "v2")), token).getStatus()).isEqualTo(404);
  }

  @Test
  @DisplayName("a HEAD by tag with a pull-only token is refused")
  void headByTagOfPullOnlyTokenIsRefused() throws Exception {
    final var repo = this.withDigestOnlyPull(this.pushedRepo().repo(), true);
    final var token = this.dockerToken(repo, "pull");

    assertThat(this.manifest(head(manifestPath(repo, TAG)), token).getStatus()).isEqualTo(403);
  }

  @Test
  @DisplayName("a GET by tag with a push token is still refused")
  void getByTagOfPusherIsRefused() throws Exception {
    final var repo = this.withDigestOnlyPull(this.pushedRepo().repo(), true);
    final var token = this.dockerToken(repo, "pull,push");

    assertThat(this.manifest(get(manifestPath(repo, TAG)), token).getStatus()).isEqualTo(403);
  }

  @Test
  @DisplayName("a HEAD by tag is refused")
  void headByTagIsRefused() throws Exception {
    final var repo = this.withDigestOnlyPull(this.pushedRepo().repo(), true);

    assertThat(this.wire.headManifest(repo, IMAGE, TAG).getStatus()).isEqualTo(403);
  }

  @Test
  @DisplayName("a pull and a HEAD by digest still work")
  void pullByDigestWorks() throws Exception {
    final var pushed = this.pushedRepo();
    final var repo = this.withDigestOnlyPull(pushed.repo(), true);

    final var pulled = this.wire.getManifest(repo, IMAGE, pushed.digest());

    assertThat(pulled.getStatus()).as(pulled.getContentAsString()).isEqualTo(200);
    assertThat(pulled.getHeader("Docker-Content-Digest")).isEqualTo(pushed.digest());
    assertThat(this.wire.headManifest(repo, IMAGE, pushed.digest()).getStatus()).isEqualTo(200);
  }

  @Test
  @DisplayName("a push by tag still works and the tag list still names it")
  void pushAndTagListAreUnaffected() throws Exception {
    final var repo = this.withDigestOnlyPull(this.pushedRepo().repo(), true);
    this.wire.pushBlobsOf(repo, IMAGE, "layer-two");

    final var pushed = this.wire.putImage(repo, IMAGE, "v2", DockerWire.imageManifest("layer-two"));

    assertThat(pushed.getStatus()).as(pushed.getContentAsString()).isEqualTo(201);
    final var tags =
        this.mockMvc
            .perform(
                get("/v2/{repo}/{image}/tags/list", repo.getName(), IMAGE)
                    .header(AUTHORIZATION, this.adminProtocolBearerToken())
                    .with(protocolPort()))
            .andReturn()
            .getResponse();
    assertThat(tags.getStatus()).as(tags.getContentAsString()).isEqualTo(200);
    assertThat(JsonPath.<List<String>>read(tags.getContentAsString(), "$.tags"))
        .contains(TAG, "v2");
  }

  @Test
  @DisplayName("switching it off serves the tag again")
  void switchingItOffServesTheTagAgain() throws Exception {
    final var repo = this.withDigestOnlyPull(this.pushedRepo().repo(), true);
    final var restored = this.withDigestOnlyPull(repo, false);

    assertThat(this.wire.getManifest(restored, IMAGE, TAG).getStatus()).isEqualTo(200);
  }
}
