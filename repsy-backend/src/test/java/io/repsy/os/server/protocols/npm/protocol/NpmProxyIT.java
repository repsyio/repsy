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
package io.repsy.os.server.protocols.npm.protocol;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.head;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.repsy.os.AbstractIT;
import io.repsy.os.server.protocols.npm.shared.storage.services.NpmStorageService;
import io.repsy.os.shared.repo.entities.Repo;
import io.repsy.os.shared.repo.services.RepoTxService;
import io.repsy.os.shared.user.entities.UserRole;
import io.repsy.protocols.shared.repo.dtos.RepoType;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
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
import tools.jackson.databind.ObjectMapper;

/**
 * RPS-2992: a package is installed through an npm proxy repository. The upstream keeps its tarballs
 * at addresses of its own, as npm.pkg.github.com does.
 */
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@DisplayName("An npm proxy repository")
class NpmProxyIT extends AbstractIT {

  private static final String ABBREVIATED =
      "application/vnd.npm.install-v1+json; q=1.0, application/json; q=0.8";
  private static final String NAME = "@acme/demo";
  private static final String DOCUMENT = "/@acme%2Fdemo";
  private static final String FILE = "/files/demo-1";
  private static final String TARBALL = "/@acme/demo/-/demo-1.0.0.tgz";
  private static final String CONTENT = "tarball-bytes";

  @Autowired private RepoTxService repoTxService;
  @Autowired private NpmStorageService npmStorageService;
  @Autowired private ObjectMapper objectMapper;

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
    this.upstream.createContext("/", this::answer);
    this.upstream.start();
    this.files.put(DOCUMENT, this.packument(Map.of("1.0.0", FILE)));
    this.files.put(FILE, CONTENT);

    final var name = uniqueRepoName("npm-proxy");
    this.npmStorageService.createRepo(
        this.repoTxService.createRepo(name, RepoType.NPM, false, null).getId());
    this.repo = this.repoRepository.findByName(name).orElseThrow();
    this.adminId =
        this.userTxService
            .create(uniqueUsername("npm-admin"), UserRole.ADMIN, VALID_PASSWORD_HASH)
            .getId();
    final var admin = this.userRepository.findById(this.adminId).orElseThrow();
    this.adminToken = this.bearerTokenFor(admin);
    this.protocolToken = this.protocolBearerTokenFor(admin);

    this.panel(
        post(this.api("/proxies"))
            .content("{\"url\":\"%s\",\"active\":true}".formatted(this.origin())));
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
    final var path = exchange.getRequestURI().getRawPath();
    this.requests.add(path);
    final var content = this.files.get(path);
    final var found = !this.down && content != null;
    final var body = found ? content.getBytes(StandardCharsets.UTF_8) : new byte[0];

    final var failure = this.down ? 503 : 404;

    exchange.sendResponseHeaders(found ? 200 : failure, found ? body.length : -1);
    exchange.getResponseBody().write(body);
    exchange.close();
  }

  /** The full packument, with the file of every version and the checksum of {@link #CONTENT}. */
  private String packument(final Map<String, String> filesByVersion) throws Exception {
    final var integrity =
        "sha512-"
            + Base64.getEncoder()
                .encodeToString(
                    MessageDigest.getInstance("SHA-512")
                        .digest(CONTENT.getBytes(StandardCharsets.UTF_8)));
    final var versions = new TreeMap<String, Object>();
    filesByVersion.forEach(
        (version, file) ->
            versions.put(
                version,
                Map.of(
                    "name", NAME,
                    "version", version,
                    "dist", Map.of("tarball", this.origin() + file, "integrity", integrity))));

    return this.objectMapper.writeValueAsString(
        Map.of(
            "name",
            NAME,
            "readme",
            "Read me",
            "dist-tags",
            Map.of("latest", versions.lastKey()),
            "time",
            Map.of("modified", "2026-01-01T00:00:00.000Z"),
            "versions",
            versions));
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

  private MockHttpServletResponse call(final MockHttpServletRequestBuilder request)
      throws Exception {
    return this.mockMvc
        .perform(request.with(protocolPort()).header(HttpHeaders.AUTHORIZATION, this.protocolToken))
        .andReturn()
        .getResponse();
  }

  private String url(final String path) {
    return "/" + this.repo.getName() + path;
  }

  private MockHttpServletResponse pull(final String path) throws Exception {
    return this.call(get(this.url(path)));
  }

  private int check(final String path) throws Exception {
    return this.call(head(this.url(path))).getStatus();
  }

  private Map<?, ?> document(final String accept) throws Exception {
    final var response = this.call(get(this.url("/" + NAME)).header(HttpHeaders.ACCEPT, accept));

    assertThat(response.getStatus()).isEqualTo(200);
    return this.objectMapper.readValue(response.getContentAsString(), Map.class);
  }

  private Set<?> versions() throws Exception {
    return ((Map<?, ?>) this.document(ABBREVIATED).get("versions")).keySet();
  }

  private void assertTarballServed() throws Exception {
    final var response = this.pull(TARBALL);

    assertThat(response.getStatus()).isEqualTo(200);
    assertThat(response.getContentAsString()).isEqualTo(CONTENT);
  }

  private Path cached(final String path) {
    return storageDirOf(this.repo).resolve(".proxy-cache").resolve(path);
  }

  private Path cachedTarball() {
    return this.cached("tarballs/@acme/demo/1.0.0.tgz");
  }

  private void expireDocument() throws IOException {
    Files.setLastModifiedTime(
        this.cached("packuments/@acme/demo/install.json"),
        FileTime.from(Instant.now().minus(Duration.ofHours(1))));
  }

  @Test
  @DisplayName("the packument names this registry, and a client gets the document it asked for")
  void packumentIsServed() throws Exception {
    final var install = this.document(ABBREVIATED);
    final var full = this.document("application/json");

    assertThat(install.containsKey("readme")).isFalse();
    assertThat(full.get("readme")).isEqualTo("Read me");
    for (final var document : List.of(install, full)) {
      final var version = (Map<?, ?>) ((Map<?, ?>) document.get("versions")).get("1.0.0");
      final var dist = (Map<?, ?>) version.get("dist");
      assertThat(String.valueOf(dist.get("tarball")))
          .doesNotContain(this.origin())
          .endsWith("/" + this.repo.getName() + TARBALL);
    }
  }

  @Test
  @DisplayName(
      "a package is read from the upstream once, then from the cache, even when it is down")
  void packageIsCached() throws Exception {
    assertThat(this.versions()).hasSize(1);
    this.assertTarballServed();
    await().atMost(Duration.ofSeconds(10)).until(() -> Files.exists(this.cachedTarball()));

    this.down = true;
    assertThat(this.versions()).hasSize(1);
    this.assertTarballServed();
    assertThat(this.check(TARBALL)).isEqualTo(200);

    assertThat(this.requests).containsExactly(DOCUMENT, FILE);
  }

  @Test
  @DisplayName("a packument is asked for again once it is old, and served old while it is down")
  void packumentExpires() throws Exception {
    assertThat(this.versions()).hasSize(1);
    this.files.put(DOCUMENT, this.packument(Map.of("1.0.0", FILE, "1.1.0", FILE)));
    assertThat(this.versions()).hasSize(1);

    this.expireDocument();
    this.down = true;
    assertThat(this.versions()).hasSize(1);

    this.down = false;
    assertThat(this.versions()).hasSize(2);
  }

  @Test
  @DisplayName("the tarball of a version newer than the cached packument is found")
  void newVersion() throws Exception {
    assertThat(this.versions()).hasSize(1);
    this.files.put(DOCUMENT, this.packument(Map.of("1.0.0", FILE, "1.1.0", FILE)));

    assertThat(this.pull("/@acme/demo/-/demo-1.1.0.tgz").getStatus()).isEqualTo(200);
    assertThat(this.pull("/@acme/demo/-/demo-9.0.0.tgz").getStatus()).isEqualTo(404);
  }

  @Test
  @DisplayName("HEAD and the dist-tags answer what the upstream has")
  void headAndTags() throws Exception {
    assertThat(this.check("/" + NAME)).isEqualTo(200);
    assertThat(this.check("/absent")).isEqualTo(404);
    assertThat(this.check(TARBALL)).isEqualTo(200);
    assertThat(this.check("/@acme/demo/-/demo-9.0.0.tgz")).isEqualTo(404);
    assertThat(this.check("/@acme/demo/-/other.tgz")).isEqualTo(404);
    assertThat(this.requests).doesNotContain(FILE);

    assertThat(this.pull("/-/package/@acme/demo/dist-tags").getContentAsString())
        .contains("\"latest\":\"1.0.0\"");
    assertThat(this.pull("/-/package/absent/dist-tags").getStatus()).isEqualTo(404);
  }

  @Test
  @DisplayName("a package nobody has is 404, and an upstream that is down is 502, not 404")
  void missingAndUnavailable() throws Exception {
    assertThat(this.pull("/absent").getStatus()).isEqualTo(404);
    assertThat(this.pull("/absent/-/absent-1.0.0.tgz").getStatus()).isEqualTo(404);

    this.down = true;
    assertThat(this.pull("/absent").getStatus()).isEqualTo(502);
    assertThat(this.check("/absent")).isEqualTo(502);
    assertThat(this.pull(TARBALL).getStatus()).isEqualTo(502);
    assertThat(this.check(TARBALL)).isEqualTo(502);
  }

  @Test
  @DisplayName("a path that is no package name is not asked for upstream")
  void oddNames() throws Exception {
    assertThat(this.pull("/demo/latest").getStatus()).isEqualTo(404);
    assertThat(this.pull("/.hidden").getStatus()).isEqualTo(404);
    assertThat(this.requests).isEmpty();
  }

  @Test
  @DisplayName("a tarball that does not match its checksum is neither completed nor cached")
  void wrongTarballIsRefused() throws Exception {
    this.files.put(FILE, "poison-bytes!");

    final var response = this.pull(TARBALL);

    assertThat(response.getStatus()).isEqualTo(502);
    assertThat(response.getContentAsByteArray()).isEmpty();
    assertThat(this.cachedTarball()).doesNotExist();
  }

  @Test
  @DisplayName("a published package hides the one of the same name upstream, every version of it")
  void publishedPackageIsNotMixed() throws Exception {
    assertThat(this.versions()).hasSize(1);
    final var published =
        this.call(
            put(this.url("/" + NAME))
                .contentType(MediaType.APPLICATION_JSON)
                .content(this.publication()));
    assertThat(published.getStatus()).as(published.getContentAsString()).isEqualTo(200);
    this.requests.clear();

    assertThat(this.versions().stream().map(String::valueOf)).containsExactly("5.0.0");
    assertThat(this.pull(TARBALL).getStatus()).isEqualTo(404);
    assertThat(this.check(TARBALL)).isEqualTo(404);
    assertThat(this.requests).isEmpty();
  }

  private String publication() {
    final var tarball = Base64.getEncoder().encodeToString("own".getBytes(StandardCharsets.UTF_8));

    return this.objectMapper.writeValueAsString(
        Map.of(
            "_id", NAME,
            "name", NAME,
            "dist-tags", Map.of("latest", "5.0.0"),
            "versions",
                Map.of(
                    "5.0.0",
                    Map.of(
                        "name",
                        NAME,
                        "version",
                        "5.0.0",
                        "dist",
                        Map.of("tarball", "http://localhost" + this.url("/@acme/demo/-/x")))),
            "_attachments",
                Map.of(
                    "@acme/demo-5.0.0.tgz",
                    Map.of(
                        "content_type",
                        "application/octet-stream",
                        "data",
                        tarball,
                        "length",
                        3))));
  }

  @Test
  @DisplayName("without the cache every request goes to the upstream and nothing is stored")
  void withoutCache() throws Exception {
    this.panel(patch(this.api("/cache")).content("{\"cacheEnabled\":false}"));

    assertThat(this.versions()).hasSize(1);
    this.assertTarballServed();

    assertThat(this.requests).containsExactly(DOCUMENT, DOCUMENT, FILE);
    assertThat(this.cached("")).doesNotExist();
  }

  @Test
  @DisplayName("an upstream that is switched off is not asked")
  void switchedOff() throws Exception {
    this.panel(patch(this.api("/proxy")).content("{\"proxyEnabled\":false}"));

    assertThat(this.pull("/" + NAME).getStatus()).isEqualTo(404);
    assertThat(this.pull(TARBALL).getStatus()).isEqualTo(404);
    assertThat(this.requests).isEmpty();
  }
}
