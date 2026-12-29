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
package io.repsy.os.server.protocols.helm;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.head;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.repsy.os.AbstractIT;
import io.repsy.os.server.protocols.helm.shared.storage.services.HelmStorageService;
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
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import org.apache.commons.codec.digest.DigestUtils;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.request.AbstractMockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.yaml.snakeyaml.Yaml;

/**
 * RPS-2996: charts are installed through a Helm proxy repository with two upstreams, {@code /one}
 * and {@code /two}, whose archives are at addresses of their own.
 */
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@DisplayName("A Helm proxy repository")
class HelmProxyIT extends AbstractIT {

  private static final String INDEX = "/index.yaml";
  private static final String ONE = "/one/index.yaml";
  private static final String TWO = "/two/index.yaml";
  private static final String WEB_FILE = "/files/web";
  private static final String WEB = "/charts/web-app-1.0.0-rc-1.tgz";
  private static final String DB = "/charts/db-2.0.0.tgz";
  private static final String CONTENT = "chart-bytes";

  @Autowired private RepoTxService repoTxService;
  @Autowired private HelmStorageService helmStorageService;

  private final Map<String, String> files = new ConcurrentHashMap<>();
  private final Set<String> down = ConcurrentHashMap.newKeySet();
  private final List<String> requests = new CopyOnWriteArrayList<>();
  private HttpServer upstream;
  private Repo repo;
  private UUID adminId;
  private String adminToken;
  private String protocolToken;

  @BeforeEach
  void setUp() throws Exception {
    this.upstream =
        HttpServer.create(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0);
    this.upstream.createContext("/", this::answer);
    this.upstream.start();
    this.files.put(ONE, index(version("web-app", "1.0.0-rc-1", ".." + WEB_FILE, CONTENT)));
    this.files.put(
        TWO,
        index(
            version("web-app", "7.0.0", "web.tgz", CONTENT),
            version("db", "2.0.0", this.origin() + "/files/db", CONTENT)));
    this.files.put(WEB_FILE, CONTENT);
    this.files.put("/files/db", CONTENT);

    final var name = uniqueRepoName("helm-proxy");
    this.helmStorageService.createRepo(
        this.repoTxService.createRepo(name, RepoType.HELM, false, null).getId());
    this.repo = this.repoRepository.findByName(name).orElseThrow();
    this.adminId =
        this.userTxService
            .create(uniqueUsername("helm-admin"), UserRole.ADMIN, VALID_PASSWORD_HASH)
            .getId();
    final var admin = this.userRepository.findById(this.adminId).orElseThrow();
    this.adminToken = this.bearerTokenFor(admin);
    this.protocolToken = this.protocolBearerTokenFor(admin);

    for (final var path : List.of("/one", "/two")) {
      this.panel(
          post(this.api("/proxies"))
              .content("{\"url\":\"%s\",\"active\":true}".formatted(this.origin() + path)));
    }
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
    final var isDown = this.down.contains(path);
    final var found = !isDown && content != null;
    final var body = found ? content.getBytes(StandardCharsets.UTF_8) : new byte[0];
    final var failure = isDown ? 503 : 404;

    exchange.sendResponseHeaders(found ? 200 : failure, found ? body.length : -1);
    exchange.getResponseBody().write(body);
    exchange.close();
  }

  private static String index(final String... versions) {
    return "apiVersion: v1\nentries: {" + String.join(", ", versions) + "}\n";
  }

  private static String version(
      final String name, final String version, final String url, final String content) {
    return "%s: [{name: %s, version: %s, appVersion: \"1.10\", digest: %s, urls: [\"%s\"]}]"
        .formatted(name, name, version, DigestUtils.sha256Hex(content), url);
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

  private MockHttpServletResponse call(final AbstractMockHttpServletRequestBuilder<?> request)
      throws Exception {
    return this.mockMvc
        .perform(request.with(protocolPort()).header(HttpHeaders.AUTHORIZATION, this.protocolToken))
        .andReturn()
        .getResponse();
  }

  private MockHttpServletResponse pull(final String path) throws Exception {
    return this.call(get("/" + this.repo.getName() + path));
  }

  private MockHttpServletResponse check(final String path) throws Exception {
    return this.call(head("/" + this.repo.getName() + path));
  }

  /** The charts of the index, each with its versions. */
  private Map<String, List<Map<String, Object>>> charts() throws Exception {
    final var response = this.pull(INDEX);

    assertThat(response.getStatus()).isEqualTo(200);
    final Map<String, Object> root = new Yaml().load(response.getContentAsString());
    @SuppressWarnings("unchecked")
    final var entries = (Map<String, List<Map<String, Object>>>) root.get("entries");
    return entries;
  }

  private void assertChartServed(final String path) throws Exception {
    final var response = this.pull(path);

    assertThat(response.getStatus()).isEqualTo(200);
    assertThat(response.getContentAsString()).isEqualTo(CONTENT);
  }

  private Path cached(final String path) {
    return storageDirOf(this.repo).resolve(".proxy-cache").resolve(path);
  }

  private Path cachedChart() {
    return this.cached("charts/" + DigestUtils.sha256Hex(CONTENT) + ".tgz");
  }

  private void awaitCachedChart() {
    await().atMost(Duration.ofSeconds(10)).until(() -> Files.exists(this.cachedChart()));
  }

  private void expireIndexes() throws IOException {
    for (final var path : List.of("/one", "/two")) {
      Files.setLastModifiedTime(
          this.cached("indexes/" + DigestUtils.sha256Hex(this.origin() + path) + ".gz"),
          FileTime.from(Instant.now().minus(Duration.ofHours(1))));
    }
  }

  private void publish(final String name, final String version) throws Exception {
    final var response =
        this.call(
            multipart("/api/{repo}/charts", this.repo.getName())
                .file(
                    new MockMultipartFile(
                        "chart",
                        name + ".tgz",
                        MediaType.APPLICATION_OCTET_STREAM_VALUE,
                        HelmChartFixtures.chart(name, version))));

    assertThat(response.getStatus()).isEqualTo(201);
  }

  @Test
  @DisplayName("the index has the charts of every upstream, a name from the first one that has it")
  void indexIsMerged() throws Exception {
    this.publish("own", "1.0.0");

    final var charts = this.charts();

    assertThat(charts).containsOnlyKeys("own", "web-app", "db");
    assertThat(charts.get("web-app")).hasSize(1);
    assertThat(charts.get("web-app").getFirst())
        .containsEntry("version", "1.0.0-rc-1")
        .containsEntry("appVersion", "1.10")
        .containsEntry("digest", DigestUtils.sha256Hex(CONTENT))
        .containsEntry("urls", List.of(WEB.substring(1)));
    assertThat(this.pull("/charts/web-app-7.0.0.tgz").getStatus()).isEqualTo(404);
    assertThat(this.requests).containsExactly(ONE, TWO);
  }

  @Test
  @DisplayName("a chart is read from the upstream once, then from the cache, even when it is down")
  void chartIsCached() throws Exception {
    this.assertChartServed(WEB);
    this.awaitCachedChart();
    this.charts();

    this.down.addAll(this.files.keySet());
    this.expireIndexes();
    this.assertChartServed(WEB);
    this.assertChartServed(DB);

    assertThat(this.check(WEB).getContentLengthLong()).isEqualTo(CONTENT.length());
    assertThat(this.charts()).containsOnlyKeys("web-app", "db");
    assertThat(this.requests).containsOnlyOnce(WEB_FILE).doesNotContain("/files/db");
  }

  @Test
  @DisplayName("an index is asked for again once it is old")
  void indexExpires() throws Exception {
    this.charts();
    this.files.put(ONE, index(version("web-app", "1.1.0", "web.tgz", CONTENT)));
    assertThat(this.charts().get("web-app").getFirst()).containsEntry("version", "1.0.0-rc-1");

    this.expireIndexes();
    assertThat(this.charts().get("web-app").getFirst()).containsEntry("version", "1.1.0");
  }

  @Test
  @DisplayName("an index that would lack the charts of an upstream is 502, as is one without it")
  void missingUpstreamIndex() throws Exception {
    this.down.add(TWO);
    assertThat(this.pull(INDEX).getStatus()).isEqualTo(502);
    assertThat(this.check(INDEX).getStatus()).isEqualTo(502);
    assertThat(this.pull(DB).getStatus()).isEqualTo(502);
    assertThat(this.check(DB).getStatus()).isEqualTo(502);
    this.assertChartServed(WEB);

    this.down.clear();
    this.files.remove(TWO);
    assertThat(this.pull(INDEX).getStatus()).isEqualTo(502);
  }

  @Test
  @DisplayName("a chart whose archive is gone is 404, and one that cannot be fetched is 502")
  void missingAndUnavailable() throws Exception {
    assertThat(this.pull("/charts/absent-1.0.0.tgz").getStatus()).isEqualTo(404);
    assertThat(this.check("/charts/absent-1.0.0.tgz").getStatus()).isEqualTo(404);

    this.down.add(WEB_FILE);
    assertThat(this.pull(WEB).getStatus()).isEqualTo(502);
    this.down.clear();
    this.files.remove(WEB_FILE);
    assertThat(this.pull(WEB).getStatus()).isEqualTo(404);
  }

  @Test
  @DisplayName("HEAD answers from the index, without reading the archive")
  void headAnswers() throws Exception {
    assertThat(this.check(INDEX).getStatus()).isEqualTo(200);
    final var response = this.check(WEB);

    assertThat(response.getStatus()).isEqualTo(200);
    assertThat(response.getContentAsByteArray()).isEmpty();
    assertThat(this.requests).containsExactly(ONE, TWO);
  }

  @Test
  @DisplayName("a chart that does not match its digest is neither completed nor cached")
  void wrongChartIsRefused() throws Exception {
    this.files.put(WEB_FILE, "poison-byte");

    final var response = this.pull(WEB);

    assertThat(response.getStatus()).isEqualTo(502);
    assertThat(response.getContentAsByteArray()).isEmpty();
    assertThat(this.cachedChart()).doesNotExist();
  }

  @Test
  @DisplayName("a chart without a digest is served and not cached; an OCI one is only listed")
  void withoutDigestAndOci() throws Exception {
    this.files.put(
        ONE,
        "apiVersion: v1\nentries: {web-app: [{version: 1.0.0-rc-1, urls: [%s]}, {version: 2.0.0,"
                .formatted(this.origin() + WEB_FILE)
            + " urls: ['oci://127.0.0.1/web-app:2.0.0']}]}");

    this.assertChartServed(WEB);
    this.assertChartServed(WEB);
    assertThat(this.requests.stream().filter(WEB_FILE::equals)).hasSize(2);
    assertThat(this.charts().get("web-app")).hasSize(2);
    assertThat(this.pull("/charts/web-app-2.0.0.tgz").getStatus()).isEqualTo(404);
    assertThat(this.check("/charts/web-app-2.0.0.tgz").getStatus()).isEqualTo(404);
  }

  @Test
  @DisplayName("a published chart hides the one of the same name upstream, every version of it")
  void publishedChartIsNotMixed() throws Exception {
    this.assertChartServed(WEB);
    this.publish("web-app", "5.0.0");

    assertThat(this.charts().get("web-app"))
        .extracting(chart -> chart.get("version"))
        .containsExactly("5.0.0");
    assertThat(this.pull(WEB).getStatus()).isEqualTo(404);
    assertThat(this.check(WEB).getStatus()).isEqualTo(404);
    assertThat(this.check("/charts/web-app-5.0.0.tgz").getStatus()).isEqualTo(200);
  }

  @Test
  @DisplayName("without the cache every request goes to the upstream and nothing is stored")
  void withoutCache() throws Exception {
    this.panel(patch(this.api("/cache")).content("{\"cacheEnabled\":false}"));

    this.charts();
    this.assertChartServed(WEB);

    assertThat(this.requests).containsExactly(ONE, TWO, ONE, WEB_FILE);
    assertThat(this.cached("")).doesNotExist();
  }

  @Test
  @DisplayName("an upstream that is switched off is not asked")
  void switchedOff() throws Exception {
    this.panel(patch(this.api("/proxy")).content("{\"proxyEnabled\":false}"));

    assertThat(this.charts()).isEmpty();
    assertThat(this.pull(WEB).getStatus()).isEqualTo(404);
    assertThat(this.check(WEB).getStatus()).isEqualTo(404);
    assertThat(this.requests).isEmpty();
  }
}
