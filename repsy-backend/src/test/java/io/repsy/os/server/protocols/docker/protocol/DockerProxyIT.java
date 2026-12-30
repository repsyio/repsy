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
package io.repsy.os.server.protocols.docker.protocol;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.head;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.repsy.os.AbstractIT;
import io.repsy.os.server.protocols.docker.shared.storage.services.DockerStorageService;
import io.repsy.os.shared.repo.entities.Repo;
import io.repsy.os.shared.repo.services.RepoTxService;
import io.repsy.os.shared.user.entities.UserRole;
import io.repsy.protocols.shared.repo.dtos.RepoType;
import io.repsy.protocols.shared.utils.BlobDigests;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * RPS-2991: an image is pulled through a Docker proxy repository, from a registry that asks for a
 * token. The blob pull runs outside a transaction, so the rows are committed and deleted here.
 */
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@DisplayName("A Docker proxy repository")
class DockerProxyIT extends AbstractIT {

  private static final String LAYER = "layer-bytes";
  private static final String LAYER_DIGEST = digestOf(LAYER);
  private static final String MANIFEST = manifest(LAYER_DIGEST);
  private static final String MANIFEST_DIGEST = digestOf(MANIFEST);
  private static final String INDEX =
      "{\"schemaVersion\":2,\"mediaType\":\"application/vnd.oci.image.index.v1+json\","
          + "\"manifests\":[{\"digest\":\"%s\"}]}".formatted(MANIFEST_DIGEST);
  private static final String TAG = "/app/manifests/1.0";
  private static final String BLOB = "/app/blobs/" + LAYER_DIGEST;
  private static final String CONTENT_DIGEST = "Docker-Content-Digest";

  @Autowired private RepoTxService repoTxService;
  @Autowired private DockerStorageService dockerStorageService;

  private final Map<String, String> files = new ConcurrentHashMap<>();
  private final List<String> requests = new CopyOnWriteArrayList<>();
  private HttpServer upstream;
  private Repo repo;
  private UUID adminId;
  private String adminToken;
  private String protocolToken;
  private volatile boolean down;

  @BeforeEach
  void setUp() throws Exception {
    this.upstream =
        HttpServer.create(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0);
    this.upstream.createContext("/v2/team", this::answer);
    this.upstream.createContext("/token", exchange -> send(exchange, 200, "{\"token\":\"t\"}"));
    this.upstream.start();
    this.files.put(TAG, INDEX);
    this.files.put("/app/manifests/" + MANIFEST_DIGEST, MANIFEST);
    this.files.put(BLOB, LAYER);

    final var name = uniqueRepoName("docker-proxy");
    this.dockerStorageService.createRepo(
        this.repoTxService.createRepo(name, RepoType.DOCKER, false, null).getId());
    this.repo = this.repoRepository.findByName(name).orElseThrow();
    this.adminId =
        this.userTxService
            .create(uniqueUsername("docker-admin"), UserRole.ADMIN, VALID_PASSWORD_HASH)
            .getId();
    final var admin = this.userRepository.findById(this.adminId).orElseThrow();
    this.adminToken = this.bearerTokenFor(admin);
    this.protocolToken = this.protocolBearerTokenFor(admin);

    this.panel(
        post(this.api("/proxies"))
            .content("{\"url\":\"%s/team\",\"active\":true}".formatted(this.origin())));
    this.panel(patch(this.api("/proxy")).content("{\"proxyEnabled\":true}"));
    this.panel(patch(this.api("/cache")).content("{\"cacheEnabled\":true}"));
  }

  @AfterEach
  void tearDown() {
    this.upstream.stop(0);
    this.jdbcTemplate.update("delete from repo where id = ?", this.repo.getId());
    this.deleteCommittedUsers(List.of(this.adminId));
  }

  private String origin() {
    return "http://127.0.0.1:" + this.upstream.getAddress().getPort();
  }

  private void answer(final HttpExchange exchange) throws IOException {
    if (exchange.getRequestHeaders().getFirst("Authorization") == null) {
      exchange
          .getResponseHeaders()
          .add("WWW-Authenticate", "Bearer realm=\"%s/token\"".formatted(this.origin()));
      send(exchange, 401, "");
      return;
    }

    final var path = exchange.getRequestURI().getPath().substring("/v2/team".length());
    this.requests.add(path);
    final var content = this.files.get(path);

    if (this.down) {
      send(exchange, 503, "");
    } else {
      send(exchange, content == null ? 404 : 200, content == null ? "" : content);
    }
  }

  private static void send(final HttpExchange exchange, final int status, final String content)
      throws IOException {
    final var body = content.getBytes(StandardCharsets.UTF_8);
    exchange.sendResponseHeaders(status, body.length == 0 ? -1 : body.length);
    exchange.getResponseBody().write(body);
    exchange.close();
  }

  private static String digestOf(final String content) {
    return "sha256:" + BlobDigests.sha256Hex(content.getBytes(StandardCharsets.UTF_8));
  }

  private static String manifest(final String layerDigest) {
    return "{\"schemaVersion\":2,\"layers\":[{\"digest\":\"%s\"}]}".formatted(layerDigest);
  }

  private String api(final String suffix) {
    return "/api/repos/" + this.repo.getName() + suffix;
  }

  private void panel(final MockHttpServletRequestBuilder request) throws Exception {
    this.perform(
            request
                .header(HttpHeaders.AUTHORIZATION, this.adminToken)
                .contentType(MediaType.APPLICATION_JSON))
        .andExpect(status().is2xxSuccessful());
  }

  private MockHttpServletResponse pull(final String path) throws Exception {
    return this.mockMvc
        .perform(
            get("/v2/" + this.repo.getName() + path)
                .with(protocolPort())
                .header(HttpHeaders.AUTHORIZATION, this.protocolToken))
        .andReturn()
        .getResponse();
  }

  private MockHttpServletResponse check(final String path) throws Exception {
    return this.mockMvc
        .perform(
            head("/v2/" + this.repo.getName() + path)
                .with(protocolPort())
                .header(HttpHeaders.AUTHORIZATION, this.protocolToken))
        .andReturn()
        .getResponse();
  }

  private void assertServed(final String path, final String content) throws Exception {
    final var response = this.pull(path);

    assertThat(response.getStatus()).as(path).isEqualTo(200);
    assertThat(response.getContentAsString()).isEqualTo(content);
    assertThat(response.getHeader(CONTENT_DIGEST)).isEqualTo(digestOf(content));
  }

  private Path cached(final String path) {
    return storageDirOf(this.repo).resolve(".proxy-cache").resolve(path);
  }

  private void awaitCachedLayer() {
    await().atMost(Duration.ofSeconds(10)).until(() -> Files.exists(this.cachedLayer()));
  }

  private Path cachedLayer() {
    return this.cached("blobs/" + LAYER_DIGEST);
  }

  @Test
  @DisplayName(
      "an image is pulled from the upstream once, then from the cache, even when it is down")
  void imageIsCached() throws Exception {
    assertThat(this.check(TAG).getHeader(CONTENT_DIGEST)).isEqualTo(digestOf(INDEX));
    this.assertServed("/app/manifests/" + digestOf(INDEX), INDEX);
    this.assertServed("/app/manifests/" + MANIFEST_DIGEST, MANIFEST);
    this.assertServed(BLOB, LAYER);
    this.awaitCachedLayer();

    this.down = true;
    this.assertServed(TAG, INDEX);
    this.assertServed("/app/manifests/" + MANIFEST_DIGEST, MANIFEST);
    this.assertServed(BLOB, LAYER);

    assertThat(this.requests).containsExactly(TAG, "/app/manifests/" + MANIFEST_DIGEST, BLOB);
  }

  @Test
  @DisplayName("a tag is asked for again once it is old, and served old while the upstream is down")
  void tagExpires() throws Exception {
    this.assertServed(TAG, INDEX);
    this.files.put(TAG, MANIFEST);
    this.assertServed(TAG, INDEX);

    this.ageTag();
    this.down = true;
    this.assertServed(TAG, INDEX);

    this.down = false;
    this.assertServed(TAG, MANIFEST);
  }

  @Test
  @DisplayName(
      "the referrers tag of an image is 404 while the upstream is down, unless it is cached")
  void referrersWithoutUpstream() throws Exception {
    final var referrers = "/app/manifests/" + MANIFEST_DIGEST.replace(':', '-');

    this.down = true;
    assertThat(this.pull(referrers).getStatus()).isEqualTo(404);
    assertThat(this.pull(referrers + ".sig").getStatus()).isEqualTo(502);

    this.down = false;
    this.files.put(referrers, INDEX);
    this.assertServed(referrers, INDEX);

    this.down = true;
    this.age(MANIFEST_DIGEST.replace(':', '-'));
    this.assertServed(referrers, INDEX);
  }

  private void ageTag() throws IOException {
    this.age("1.0");
  }

  private void age(final String tag) throws IOException {
    Files.setLastModifiedTime(
        this.cached("manifests/app/" + tag),
        FileTime.from(Instant.now().minus(Duration.ofHours(1))));
  }

  @Test
  @DisplayName("an image nobody has is 404, and an upstream that is down is 502, not 404")
  void missingAndUnavailable() throws Exception {
    final var other = "/other/manifests/1.0";
    final var otherBlob = "/other/blobs/" + LAYER_DIGEST;

    assertThat(this.pull(other).getStatus()).isEqualTo(404);
    assertThat(this.check(other).getStatus()).isEqualTo(404);
    assertThat(this.pull(otherBlob).getStatus()).isEqualTo(404);

    this.down = true;
    assertThat(this.pull(other).getStatus()).isEqualTo(502);
    assertThat(this.check(other).getStatus()).isEqualTo(502);
    assertThat(this.pull(otherBlob).getStatus()).isEqualTo(502);
  }

  @Test
  @DisplayName("a reference that is neither a tag nor a digest is not asked for upstream")
  void oddReferences() throws Exception {
    assertThat(this.pull("/app/manifests/-x").getStatus()).isEqualTo(404);
    assertThat(this.requests).isEmpty();
  }

  @Test
  @DisplayName("a layer that does not match its digest is neither completed nor cached")
  void wrongLayerIsRefused() throws Exception {
    this.files.put(BLOB, "poison-bytes");

    final var response = this.pull(BLOB);

    assertThat(response.getStatus()).isEqualTo(502);
    assertThat(response.getContentAsByteArray()).isEmpty();
    assertThat(response.getContentLengthLong()).isZero();
    assertThat(this.cachedLayer()).doesNotExist();
  }

  @Test
  @DisplayName("without the cache every request goes to the upstream and nothing is stored")
  void withoutCache() throws Exception {
    this.panel(patch(this.api("/cache")).content("{\"cacheEnabled\":false}"));

    this.assertServed(TAG, INDEX);
    this.assertServed(TAG, INDEX);
    this.assertServed(BLOB, LAYER);

    assertThat(this.requests).containsExactly(TAG, TAG, BLOB);
    assertThat(this.cached("")).doesNotExist();
  }

  @Test
  @DisplayName("an upstream that is switched off is not asked")
  void switchedOff() throws Exception {
    this.panel(patch(this.api("/proxy")).content("{\"proxyEnabled\":false}"));

    assertThat(this.pull(TAG).getStatus()).isEqualTo(404);
    assertThat(this.pull(BLOB).getStatus()).isEqualTo(404);
    assertThat(this.requests).isEmpty();
  }
}
