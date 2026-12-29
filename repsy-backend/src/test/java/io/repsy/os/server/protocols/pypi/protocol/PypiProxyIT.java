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
package io.repsy.os.server.protocols.pypi.protocol;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.head;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.repsy.libs.protocol.router.ProtocolContext;
import io.repsy.libs.storage.core.dtos.RelativePath;
import io.repsy.os.AbstractIT;
import io.repsy.os.server.core.UrlParserProperties;
import io.repsy.os.server.protocols.pypi.protocol.facades.PypiProtocolFacade;
import io.repsy.os.server.protocols.pypi.shared.storage.services.PypiStorageService;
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
import java.util.Arrays;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.stream.Collectors;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * RPS-2993: a project is installed through a PyPI proxy repository. The upstream keeps its files at
 * addresses of its own, as pypi.org does.
 */
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@DisplayName("A PyPI proxy repository")
class PypiProxyIT extends AbstractIT {

  private static final String INDEX = "/simple/acme-demo/";
  private static final String FILE = "/files/ab/acme_demo";
  private static final String WHEEL = wheel("1.0.0");
  private static final String CONTENT = "wheel-bytes";
  private static final String METADATA = "Metadata-Version: 2.4";

  @Autowired private RepoTxService repoTxService;
  @Autowired private PypiStorageService pypiStorageService;
  @Autowired private PypiProtocolFacade pypiProtocolFacade;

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
    this.files.put(INDEX, this.index("1.0.0"));
    this.files.put(FILE, CONTENT);
    this.files.put(FILE + ".metadata", METADATA);

    final var name = uniqueRepoName("pypi-proxy");
    this.pypiStorageService.createRepo(
        this.repoTxService.createRepo(name, RepoType.PYPI, false, null).getId());
    this.repo = this.repoRepository.findByName(name).orElseThrow();
    this.adminId =
        this.userTxService
            .create(uniqueUsername("pypi-admin"), UserRole.ADMIN, VALID_PASSWORD_HASH)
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

  private static String wheel(final String version) {
    return "/acme-demo/-/acme_demo-" + version + "-py3-none-any.whl";
  }

  private static String sha256(final String content) throws Exception {
    return HexFormat.of()
        .formatHex(
            MessageDigest.getInstance("SHA-256").digest(content.getBytes(StandardCharsets.UTF_8)));
  }

  /** The JSON index with a wheel of every version, whose hashes are those of the contents. */
  private String index(final String... versions) throws Exception {
    final var hash = sha256(CONTENT);
    final var metadataHash = sha256(METADATA);

    return Arrays.stream(versions)
        .map(
            version ->
                """
                {"filename":"%s","url":"%s","hashes":{"sha256":"%s"},"size":%d,
                  "requires-python":">=3.9","core-metadata":{"sha256":"%s"}}
                """
                    .formatted(
                        wheel(version).substring("/acme-demo/-/".length()),
                        this.origin() + FILE,
                        hash,
                        CONTENT.length(),
                        metadataHash))
        .collect(Collectors.joining(",", "{\"files\":[", "]}"));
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

  private String page() throws Exception {
    final var response = this.pull(INDEX);

    assertThat(response.getStatus()).isEqualTo(200);
    return response.getContentAsString();
  }

  private void assertFileServed(final String path, final String content) throws Exception {
    final var response = this.pull(path);

    assertThat(response.getStatus()).isEqualTo(200);
    assertThat(response.getContentAsString()).isEqualTo(content);
  }

  private Path cached(final String path) {
    return storageDirOf(this.repo).resolve(".proxy-cache").resolve(path);
  }

  private Path cachedFile(final String suffix) {
    return this.cached("files/acme-demo/acme_demo-1.0.0-py3-none-any.whl" + suffix);
  }

  private void awaitCached(final Path file) {
    await().atMost(Duration.ofSeconds(10)).until(() -> Files.exists(file));
  }

  private void expireIndex() throws IOException {
    Files.setLastModifiedTime(
        this.cached("simple/acme-demo/index.json"),
        FileTime.from(Instant.now().minus(Duration.ofHours(1))));
  }

  @Test
  @DisplayName("the index links to this repository, with the hashes and the Python versions")
  void indexIsServed() throws Exception {
    assertThat(this.page())
        .doesNotContain(this.origin())
        .contains("/" + this.repo.getName() + WHEEL + "#sha256=" + sha256(CONTENT))
        .contains("data-requires-python=\"&gt;=3.9\"")
        .contains("data-core-metadata=\"sha256=" + sha256(METADATA));
  }

  @Test
  @DisplayName(
      "a project is read from the upstream once, then from the cache, even when it is down")
  void projectIsCached() throws Exception {
    this.page();
    this.assertFileServed(WHEEL + ".metadata", METADATA);
    this.assertFileServed(WHEEL, CONTENT);
    this.awaitCached(this.cachedFile(".metadata"));
    this.awaitCached(this.cachedFile(""));

    this.down = true;
    this.page();
    this.assertFileServed(WHEEL + ".metadata", METADATA);
    this.assertFileServed(WHEEL, CONTENT);
    assertThat(this.check(WHEEL)).isEqualTo(200);

    assertThat(this.requests).containsExactly(INDEX, FILE + ".metadata", FILE);
  }

  @Test
  @DisplayName("an index is asked for again once it is old, and served old while it is down")
  void indexExpires() throws Exception {
    this.page();
    this.files.put(INDEX, this.index("1.0.0", "1.1.0"));
    assertThat(this.page()).doesNotContain(wheel("1.1.0"));

    this.expireIndex();
    this.down = true;
    assertThat(this.page()).contains(WHEEL);

    this.down = false;
    assertThat(this.page()).contains(WHEEL).contains(wheel("1.1.0"));
  }

  @Test
  @DisplayName("a file newer than the cached index is found, by any spelling of the project")
  void newFile() throws Exception {
    this.page();
    this.files.put(INDEX, this.index("1.0.0", "1.1.0+local"));

    this.assertFileServed(wheel("1.1.0+local").replace("/acme-demo/", "/Acme.Demo/"), CONTENT);
    assertThat(this.pull(wheel("9.0.0")).getStatus()).isEqualTo(404);
  }

  @Test
  @DisplayName("HEAD answers what the upstream has, without reading the file")
  void headAnswers() throws Exception {
    final var response = this.call(head(this.url(WHEEL)));

    assertThat(response.getStatus()).isEqualTo(200);
    assertThat(response.getContentLengthLong()).isEqualTo(CONTENT.length());
    assertThat(this.check(WHEEL + ".metadata")).isEqualTo(200);
    assertThat(this.check(wheel("9.0.0"))).isEqualTo(404);
    assertThat(this.check(INDEX)).isEqualTo(200);
    assertThat(this.check("/simple/absent/")).isEqualTo(404);
    assertThat(this.requests).doesNotContain(FILE, FILE + ".metadata");
  }

  @Test
  @DisplayName("a project nobody has is 404, and an upstream that is down is 502, not 404")
  void missingAndUnavailable() throws Exception {
    assertThat(this.pull("/simple/absent/").getStatus()).isEqualTo(404);
    assertThat(this.pull("/absent/-/absent-1.0.0.tar.gz").getStatus()).isEqualTo(404);

    this.down = true;
    assertThat(this.pull("/simple/absent/").getStatus()).isEqualTo(502);
    assertThat(this.check("/simple/absent/")).isEqualTo(502);
    assertThat(this.pull(WHEEL).getStatus()).isEqualTo(502);
    assertThat(this.check(WHEEL)).isEqualTo(502);
  }

  @Test
  @DisplayName("a path that is no project name is not asked for upstream")
  void oddNames() throws Exception {
    assertThat(this.pull("/~demo/-/demo-1.0.0.tar.gz").getStatus()).isEqualTo(404);
    assertThat(this.requests).isEmpty();
  }

  @Test
  @DisplayName("a file that does not match its hash is neither completed nor cached")
  void wrongFileIsRefused() throws Exception {
    this.files.put(FILE, "poison-byte");

    final var response = this.pull(WHEEL);

    assertThat(response.getStatus()).isEqualTo(502);
    assertThat(response.getContentAsByteArray()).isEmpty();
    assertThat(this.cachedFile("")).doesNotExist();
  }

  @Test
  @DisplayName("a published project hides the one of the same name upstream, every release of it")
  void publishedProjectIsNotMixed() throws Exception {
    assertThat(this.page()).contains(WHEEL);
    this.publish();
    this.requests.clear();

    assertThat(this.page()).contains("acme_demo-5.0.0.tar.gz").doesNotContain(WHEEL);
    assertThat(this.pull(WHEEL).getStatus()).isEqualTo(404);
    assertThat(this.check(WHEEL)).isEqualTo(404);
    assertThat(this.check("/acme-demo/-/acme_demo-5.0.0.tar.gz")).isEqualTo(200);
    assertThat(this.requests).isEmpty();
  }

  private void publish() throws Exception {
    final var context = new ProtocolContext();
    context.addProperty(
        "urlProperties",
        UrlParserProperties.builder()
            .repoName(this.repo.getName())
            .relativePath(new RelativePath(""))
            .repoInfo(this.repoTxService.getRepoByName(this.repo.getName()))
            .build());
    final var form =
        new HashMap<String, Object>(
            Map.of("name", "acme-demo", "version", "5.0.0", "sha256_digest", sha256("own")));

    this.pypiProtocolFacade.uploadPackage(
        context,
        form,
        new MockMultipartFile(
            "content",
            "acme_demo-5.0.0.tar.gz",
            MediaType.APPLICATION_OCTET_STREAM_VALUE,
            "own".getBytes(StandardCharsets.UTF_8)));
  }

  @Test
  @DisplayName("without the cache every request goes to the upstream and nothing is stored")
  void withoutCache() throws Exception {
    this.panel(patch(this.api("/cache")).content("{\"cacheEnabled\":false}"));

    this.page();
    this.assertFileServed(WHEEL, CONTENT);

    assertThat(this.requests).containsExactly(INDEX, INDEX, FILE);
    assertThat(this.cached("")).doesNotExist();
  }

  @Test
  @DisplayName("an upstream that is switched off is not asked")
  void switchedOff() throws Exception {
    this.panel(patch(this.api("/proxy")).content("{\"proxyEnabled\":false}"));

    assertThat(this.pull(INDEX).getStatus()).isEqualTo(404);
    assertThat(this.pull(WHEEL).getStatus()).isEqualTo(404);
    assertThat(this.check(WHEEL)).isEqualTo(404);
    assertThat(this.requests).isEmpty();
  }
}
