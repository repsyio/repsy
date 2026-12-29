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
package io.repsy.os.server.protocols.golang.protocol;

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
import io.repsy.os.server.protocols.golang.shared.storage.services.GoStorageService;
import io.repsy.os.shared.repo.entities.Repo;
import io.repsy.os.shared.repo.services.RepoTxService;
import io.repsy.os.shared.user.entities.UserRole;
import io.repsy.protocols.shared.repo.dtos.RepoType;
import java.io.ByteArrayOutputStream;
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
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** RPS-2994: a module is downloaded through a Go proxy repository. */
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@DisplayName("A Go proxy repository")
class GoProxyIT extends AbstractIT {

  private static final String MODULE = "example.com/Acme/demo";
  private static final String BASE = "/example.com/!acme/demo";
  private static final String LIST = BASE + "/@v/list";
  private static final String LATEST = BASE + "/@latest";
  private static final String QUERY = BASE + "/@v/main.info";
  private static final String INFO = BASE + "/@v/v1.0.0.info";
  private static final String MOD = BASE + "/@v/v1.0.0.mod";
  private static final String ZIP = BASE + "/@v/v1.0.0.zip";
  private static final String INFO_JSON = "{\"Version\":\"v1.0.0\"}";

  @Autowired private RepoTxService repoTxService;
  @Autowired private GoStorageService goStorageService;

  private final Map<String, byte[]> files = new ConcurrentHashMap<>();
  private final List<String> requests = new CopyOnWriteArrayList<>();
  private HttpServer upstream;
  private Repo repo;
  private UUID adminId;
  private String adminToken;
  private String protocolToken;
  private volatile int failure;
  private volatile long missingBytes;

  @BeforeEach
  void setUp() throws Exception {
    this.upstream =
        HttpServer.create(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0);
    this.upstream.createContext("/", this::answer);
    this.upstream.start();
    this.publishUpstream(LIST, "v1.0.0\n");
    this.publishUpstream(LATEST, INFO_JSON);
    this.publishUpstream(QUERY, INFO_JSON);
    this.publishUpstream(INFO, INFO_JSON);
    this.publishUpstream(MOD, "module " + MODULE + "\n");
    this.files.put(ZIP, moduleZip("v1.0.0"));

    final var name = uniqueRepoName("go-proxy");
    this.goStorageService.createRepo(
        this.repoTxService.createRepo(name, RepoType.GOLANG, false, null).getId());
    this.repo = this.repoRepository.findByName(name).orElseThrow();
    this.adminId =
        this.userTxService
            .create(uniqueUsername("go-admin"), UserRole.ADMIN, VALID_PASSWORD_HASH)
            .getId();
    final var admin = this.userRepository.findById(this.adminId).orElseThrow();
    this.adminToken = this.bearerTokenFor(admin);
    this.protocolToken = this.protocolBearerTokenFor(admin);

    this.panel(
        post(this.api("/proxies"))
            .content(
                "{\"url\":\"http://127.0.0.1:%d\",\"active\":true}"
                    .formatted(this.upstream.getAddress().getPort())));
    this.panel(patch(this.api("/proxy")).content("{\"proxyEnabled\":true}"));
    this.panel(patch(this.api("/cache")).content("{\"cacheEnabled\":true}"));
  }

  @AfterEach
  void tearDown() {
    this.upstream.stop(0);
    this.jdbcTemplate.update("delete from repo where id = ?", this.repo.getId());
    this.deleteCommittedUsers(List.of(this.adminId));
  }

  private void publishUpstream(final String path, final String content) {
    this.files.put(path, content.getBytes(StandardCharsets.UTF_8));
  }

  private void answer(final HttpExchange exchange) throws IOException {
    final var path = exchange.getRequestURI().getRawPath();
    this.requests.add(path);
    final var content = this.files.get(path);

    if (this.failure != 0 || content == null) {
      exchange.sendResponseHeaders(this.failure != 0 ? this.failure : 404, -1);
    } else {
      final var length = content.length + this.missingBytes;
      exchange.sendResponseHeaders(200, length == 0 ? -1 : length);
      exchange.getResponseBody().write(content);
    }

    exchange.close();
  }

  private static byte[] moduleZip(final String version) throws IOException {
    final var out = new ByteArrayOutputStream();

    try (var zip = new ZipOutputStream(out)) {
      zip.putNextEntry(new ZipEntry(MODULE + "@" + version + "/go.mod"));
      zip.write(("module " + MODULE + "\n\ngo 1.21\n").getBytes(StandardCharsets.UTF_8));
      zip.closeEntry();
    }

    return out.toByteArray();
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

  private int statusOf(final String path) throws Exception {
    return this.call(get(this.url(path))).getStatus();
  }

  private MockHttpServletResponse check(final String path) throws Exception {
    return this.call(head(this.url(path)));
  }

  private String text(final String path) throws Exception {
    final var response = this.call(get(this.url(path)));

    assertThat(response.getStatus()).as(path).isEqualTo(200);
    return response.getContentAsString();
  }

  private void assertZipServed() throws Exception {
    final var response = this.call(get(this.url(ZIP)));

    assertThat(response.getStatus()).isEqualTo(200);
    assertThat(response.getContentAsByteArray()).isEqualTo(this.files.get(ZIP));
  }

  private Path cached(final String path) {
    return storageDirOf(this.repo).resolve(".proxy-cache").resolve(path.substring(1));
  }

  private void awaitCachedZip() {
    await().atMost(Duration.ofSeconds(10)).until(() -> Files.exists(this.cached(ZIP)));
  }

  private void expire(final String path) throws IOException {
    Files.setLastModifiedTime(
        this.cached(path), FileTime.from(Instant.now().minus(Duration.ofHours(1))));
  }

  @Test
  @DisplayName("a module is read from the upstream once, then from the cache, even when it is down")
  void moduleIsCached() throws Exception {
    final var paths = List.of(LIST, LATEST, QUERY, INFO, MOD);
    for (final var path : paths) {
      assertThat(this.text(path)).isEqualTo(new String(this.files.get(path)));
    }
    this.assertZipServed();
    this.awaitCachedZip();

    this.failure = 503;
    for (final var path : paths) {
      assertThat(this.text(path)).isEqualTo(new String(this.files.get(path)));
    }
    this.assertZipServed();
    assertThat(this.check(ZIP).getContentLengthLong()).isEqualTo(this.files.get(ZIP).length);

    assertThat(this.requests).containsExactly(LIST, LATEST, QUERY, INFO, MOD, ZIP);
  }

  @ParameterizedTest
  @ValueSource(strings = {LIST, LATEST, QUERY})
  @DisplayName("what changes is asked for again once it is old, and served old while it is down")
  void changingFileExpires(final String path) throws Exception {
    final var old = this.text(path);
    this.publishUpstream(path, "newer");
    assertThat(this.text(path)).isEqualTo(old);

    this.expire(path);
    this.failure = 503;
    assertThat(this.text(path)).isEqualTo(old);

    this.failure = 0;
    assertThat(this.text(path)).isEqualTo("newer");
  }

  @Test
  @DisplayName("the files of a version are never asked for again")
  void versionDoesNotExpire() throws Exception {
    for (final var path : List.of(INFO, MOD)) {
      this.text(path);
      this.expire(path);
      this.text(path);
    }

    assertThat(this.requests).containsExactly(INFO, MOD);
  }

  @Test
  @DisplayName("an empty version list stays an answer, for the go command then asks for @latest")
  void emptyList() throws Exception {
    this.publishUpstream(LIST, "");

    assertThat(this.text(LIST)).isEmpty();
    assertThat(this.text(LIST)).isEmpty();
    assertThat(this.requests).containsExactly(LIST);
  }

  @Test
  @DisplayName("HEAD answers what the upstream has and never opens a zip")
  void headDoesNotOpenTheZip() throws Exception {
    assertThat(this.check(ZIP).getStatus()).isEqualTo(200);
    assertThat(this.check(ZIP).containsHeader(HttpHeaders.CONTENT_LENGTH)).isFalse();
    assertThat(this.check(MOD).getContentLengthLong()).isEqualTo(this.files.get(MOD).length);
    assertThat(this.check(BASE + "/@v/v9.0.0.zip").getStatus()).isEqualTo(404);
    assertThat(this.check(BASE + "/@v/v9.0.0.mod").getStatus()).isEqualTo(404);
    assertThat(this.requests).contains(INFO).doesNotContain(ZIP);
  }

  @ParameterizedTest
  @ValueSource(strings = {LIST, LATEST, QUERY, INFO, MOD, ZIP})
  @DisplayName("what nobody has is 404, and an upstream that is down is 502, not 404")
  void missingAndUnavailable(final String path) throws Exception {
    this.files.clear();
    assertThat(this.statusOf(path)).isEqualTo(404);
    this.failure = 410;
    assertThat(this.statusOf(path)).isEqualTo(404);

    this.failure = 503;
    assertThat(this.statusOf(path)).isEqualTo(502);
    assertThat(this.check(path).getStatus()).isEqualTo(502);
  }

  @Test
  @DisplayName("a path that is none of the protocol is not asked for upstream")
  void oddPaths() throws Exception {
    assertThat(this.statusOf("/sumdb/sum.golang.org/supported")).isEqualTo(404);
    assertThat(this.statusOf(BASE + "/@v/main.zip")).isEqualTo(404);
    assertThat(this.statusOf("/.hidden/@v/list")).isEqualTo(404);
    assertThat(this.requests).isEmpty();
  }

  @Test
  @DisplayName("a zip that breaks off is neither completed nor cached")
  void incompleteZip() throws Exception {
    this.missingBytes = 5;

    assertThat(this.statusOf(ZIP)).isEqualTo(502);
    assertThat(this.cached(ZIP)).doesNotExist();
  }

  @Test
  @DisplayName("a page in place of a file is refused and not cached")
  void pageIsRefused() throws Exception {
    this.publishUpstream(ZIP, "<html>Sign in</html>");
    this.publishUpstream(INFO, "<html>Sign in</html>");

    assertThat(this.statusOf(ZIP)).isEqualTo(502);
    assertThat(this.statusOf(INFO)).isEqualTo(502);
    assertThat(this.cached("/")).doesNotExist();
  }

  @Test
  @DisplayName("a published module hides the one of the same path upstream, every version of it")
  void publishedModuleIsNotMixed() throws Exception {
    assertThat(this.text(INFO)).isEqualTo(INFO_JSON);
    final var published =
        this.call(
            put(this.url(BASE + "/@v/v1.5.0"))
                .contentType("application/zip")
                .content(moduleZip("v1.5.0")));
    assertThat(published.getStatus()).as(published.getContentAsString()).isEqualTo(200);
    this.requests.clear();

    assertThat(this.text(LIST)).isEqualTo("v1.5.0");
    assertThat(this.text(LATEST)).contains("v1.5.0");
    for (final var path : List.of(QUERY, INFO, MOD, ZIP)) {
      assertThat(this.statusOf(path)).as(path).isEqualTo(404);
      assertThat(this.check(path).getStatus()).as(path).isEqualTo(404);
    }
    assertThat(this.requests).isEmpty();
  }

  @Test
  @DisplayName("without the cache every request goes to the upstream and nothing is stored")
  void withoutCache() throws Exception {
    this.panel(patch(this.api("/cache")).content("{\"cacheEnabled\":false}"));

    this.text(INFO);
    this.text(INFO);
    this.assertZipServed();

    assertThat(this.requests).containsExactly(INFO, INFO, ZIP);
    assertThat(this.cached("/")).doesNotExist();
  }

  @Test
  @DisplayName("an upstream that is switched off is not asked")
  void switchedOff() throws Exception {
    this.panel(patch(this.api("/proxy")).content("{\"proxyEnabled\":false}"));

    assertThat(this.statusOf(LIST)).isEqualTo(404);
    assertThat(this.statusOf(ZIP)).isEqualTo(404);
    assertThat(this.requests).isEmpty();
  }
}
