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
package io.repsy.os.server.protocols.ruby.protocol;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.head;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.repsy.os.AbstractIT;
import io.repsy.os.server.protocols.ruby.RubyGemFixtures;
import io.repsy.os.shared.repo.entities.Repo;
import io.repsy.os.shared.repo.services.RepoTxService;
import io.repsy.os.shared.user.entities.UserRole;
import io.repsy.protocols.ruby.shared.storage.services.RubyStorageService;
import io.repsy.protocols.shared.repo.dtos.RepoType;
import java.io.ByteArrayInputStream;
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
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.zip.DeflaterOutputStream;
import java.util.zip.InflaterInputStream;
import org.apache.commons.codec.digest.DigestUtils;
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
 * RPS-2998: a gem is read through a RubyGems proxy repository. The upstream answers as rubygems.org
 * does: it knows ranges and names the digest of its {@code /versions} file.
 */
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@DisplayName("A RubyGems proxy repository")
class RubyProxyIT extends AbstractIT {

  private static final String VERSIONS = "/versions";
  private static final String INFO = "/info/x-2fa";
  private static final String GEM = "/gems/x-2fa-1.0.gem";
  private static final String NATIVE_GEM = "/gems/x-2fa-1.0-x86_64-linux-gnu.gem";
  private static final String GEMSPEC = "/quick/Marshal.4.8/x-2fa-1.0.gemspec.rz";
  private static final String HEADER = "created_at: 2026-01-01T00:00:00Z\n---\n";
  private static final String UPSTREAM_VERSIONS = HEADER + "x-2fa 1.0,1.0-x86_64-linux-gnu aa\n";
  private static final String CONTENT = "gem-bytes";
  private static final byte[] SPEC = {4, 8, 'o', 'k'};

  @Autowired private RepoTxService repoTxService;
  @Autowired private RubyStorageService rubyStorageService;

  private final Map<String, byte[]> files = new ConcurrentHashMap<>();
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
    this.publishUpstream(VERSIONS, UPSTREAM_VERSIONS);
    this.publishUpstream(INFO, info("1.0") + line("1.0-x86_64-linux-gnu"));
    this.publishUpstream(GEM, CONTENT);
    this.publishUpstream(NATIVE_GEM, CONTENT);
    this.files.put(GEMSPEC, deflate(SPEC));

    final var name = uniqueRepoName("ruby-proxy");
    this.rubyStorageService.createRepo(
        this.repoTxService.createRepo(name, RepoType.RUBY, false, null).getId());
    this.repo = this.repoRepository.findByName(name).orElseThrow();
    this.adminId =
        this.userTxService
            .create(uniqueUsername("ruby-admin"), UserRole.ADMIN, VALID_PASSWORD_HASH)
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

  private void publishUpstream(final String path, final String content) {
    this.files.put(path, content.getBytes(StandardCharsets.UTF_8));
  }

  private void answer(final HttpExchange exchange) throws IOException {
    final var path = exchange.getRequestURI().getRawPath();
    final var range = exchange.getRequestHeaders().getFirst("Range");
    this.requests.add(range == null ? path : path + " " + range);
    final var content = this.files.get(path);

    if (this.down || content == null) {
      exchange.sendResponseHeaders(this.down ? 503 : 404, -1);
    } else {
      final var start =
          range == null ? 0 : Integer.parseInt(range.replace("bytes=", "").replace("-", ""));
      final var body = Arrays.copyOfRange(content, start, content.length);
      final var digest = Base64.getEncoder().encodeToString(DigestUtils.sha256(content));
      exchange.getResponseHeaders().add("Repr-Digest", "sha-256=\"" + digest + "\"");
      exchange.sendResponseHeaders(range == null ? 200 : 206, body.length);
      exchange.getResponseBody().write(body);
    }

    exchange.close();
  }

  private static String info(final String version) {
    return "---\n" + line(version);
  }

  private static String line(final String version) {
    return "%s rack:>= 1|checksum:%s,ruby:>= 3.0".formatted(version, DigestUtils.sha256Hex(CONTENT))
        + '\n';
  }

  private static byte[] deflate(final byte[] bytes) throws IOException {
    final var out = new ByteArrayOutputStream();
    try (var deflate = new DeflaterOutputStream(out)) {
      deflate.write(bytes);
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

  private MockHttpServletResponse pull(final String path) throws Exception {
    return this.call(get(this.url(path)));
  }

  private MockHttpServletResponse check(final String path) throws Exception {
    return this.call(head(this.url(path)));
  }

  private void push(final String name, final String version) throws Exception {
    final var pushed =
        this.call(post(this.url("/api/v1/gems")).content(RubyGemFixtures.gem(name, version)));
    assertThat(pushed.getStatus()).as(pushed.getContentAsString()).isEqualTo(200);
  }

  private void assertServed(final String path, final String content) throws Exception {
    final var response = this.pull(path);

    assertThat(response.getStatus()).as(path).isEqualTo(200);
    assertThat(response.getContentAsString()).isEqualTo(content);
  }

  private void assertStatus(final String path, final int status) throws Exception {
    assertThat(this.pull(path).getStatus()).as("GET " + path).isEqualTo(status);
    assertThat(this.check(path).getStatus()).as("HEAD " + path).isEqualTo(status);
  }

  private Path cached(final String path) {
    return storageDirOf(this.repo).resolve(".proxy-cache").resolve(path);
  }

  private Path cachedGem() {
    return this.cached("gems/x-2fa/x-2fa-1.0.gem");
  }

  private Path cachedVersions() {
    return this.cached("versions/" + DigestUtils.sha256Hex(this.origin()));
  }

  private static void awaitFile(final Path file) {
    await().atMost(Duration.ofSeconds(10)).until(() -> Files.exists(file));
  }

  private static void expire(final Path file) throws IOException {
    Files.setLastModifiedTime(file, FileTime.from(Instant.now().minus(Duration.ofHours(1))));
  }

  @Test
  @DisplayName("an index is served as the upstream wrote it")
  void infoIsServed() throws Exception {
    this.assertServed(INFO, info("1.0") + line("1.0-x86_64-linux-gnu"));
    assertThat(this.pull(INFO).getContentType()).startsWith(MediaType.TEXT_PLAIN_VALUE);
  }

  @Test
  @DisplayName("a gem is read from the upstream once, then from the cache, even when it is down")
  void gemIsCached() throws Exception {
    this.assertServed(GEM, CONTENT);
    awaitFile(this.cachedGem());

    this.down = true;
    this.assertServed(GEM, CONTENT);
    assertThat(this.check(GEM).getStatus()).isEqualTo(200);

    // x-2fa is the longest name the file can have, so x is never asked for.
    assertThat(this.requests).containsExactly(INFO, GEM);
  }

  @Test
  @DisplayName("a gem of a platform is found by its file name")
  void nativeGem() throws Exception {
    this.assertServed(NATIVE_GEM, CONTENT);
    this.assertStatus("/gems/x-2fa-1.0-x86_64-linux.gem", 404);
  }

  @Test
  @DisplayName("a gemspec is read from the upstream once")
  void gemspecIsCached() throws Exception {
    for (var i = 0; i < 2; i++) {
      final var response = this.pull(GEMSPEC);
      assertThat(response.getStatus()).isEqualTo(200);
      assertThat(
              new InflaterInputStream(new ByteArrayInputStream(response.getContentAsByteArray()))
                  .readAllBytes())
          .isEqualTo(SPEC);
    }

    assertThat(this.requests).containsExactly(INFO, GEMSPEC);
  }

  @Test
  @DisplayName("the versions are passed on the first time, then answer their digests and ranges")
  void versionsAreServed() throws Exception {
    this.push("mine", "2.0.0");
    final var first = this.pull(VERSIONS);
    awaitFile(this.cachedVersions());
    final var second = this.pull(VERSIONS);
    final var body = second.getContentAsByteArray();
    final var etag = "\"" + DigestUtils.md5Hex(body) + "\"";

    assertThat(first.getHeader(HttpHeaders.ETAG)).isNull();
    assertThat(first.getContentAsByteArray()).isEqualTo(body);
    assertThat(new String(body, StandardCharsets.UTF_8))
        .matches("(?s)" + HEADER + "mine 2.0.0 \\w{32}\nx-2fa 1.0,1.0-x86_64-linux-gnu aa\n");
    assertThat(second.getHeader(HttpHeaders.ETAG)).isEqualTo(etag);
    assertThat(second.getHeader("Repr-Digest"))
        .isEqualTo(
            "sha-256=:%s:".formatted(Base64.getEncoder().encodeToString(DigestUtils.sha256(body))));

    final var tail =
        this.call(
            get(this.url(VERSIONS)).header(HttpHeaders.RANGE, "bytes=" + (body.length - 4) + "-"));
    assertThat(tail.getStatus()).isEqualTo(206);
    assertThat(tail.getContentAsString()).isEqualTo(" aa\n");
    assertThat(tail.getHeader(HttpHeaders.ETAG)).isEqualTo(etag);
    final var unchanged =
        this.call(get(this.url(VERSIONS)).header(HttpHeaders.IF_NONE_MATCH, etag));
    assertThat(unchanged.getStatus()).isEqualTo(304);
    assertThat(this.requests).containsExactly(VERSIONS);
  }

  @Test
  @DisplayName("old versions are brought up to date with their end, and served while it is down")
  void versionsAreAppended() throws Exception {
    this.pull(VERSIONS);
    awaitFile(this.cachedVersions());
    this.publishUpstream(VERSIONS, UPSTREAM_VERSIONS + "new 1.0 bb\n");
    this.assertServed(VERSIONS, UPSTREAM_VERSIONS);

    expire(this.cachedVersions());
    this.down = true;
    this.assertServed(VERSIONS, UPSTREAM_VERSIONS);

    this.down = false;
    this.assertServed(VERSIONS, UPSTREAM_VERSIONS + "new 1.0 bb\n");
    this.assertServed(VERSIONS, UPSTREAM_VERSIONS + "new 1.0 bb\n");
    final var tail = VERSIONS + " bytes=" + (UPSTREAM_VERSIONS.length() - 1) + "-";
    assertThat(this.requests).containsExactly(VERSIONS, tail, tail);
  }

  @Test
  @DisplayName("versions that were written anew upstream are read as a whole")
  void versionsAreRewritten() throws Exception {
    this.pull(VERSIONS);
    awaitFile(this.cachedVersions());
    final var rewritten = HEADER + "another 1.0 cc\nx-2fa 1.0,1.0-x86_64-linux-gnu dd\n";
    this.publishUpstream(VERSIONS, rewritten);

    expire(this.cachedVersions());

    this.assertServed(VERSIONS, rewritten);
    assertThat(this.requests).hasSize(3);
  }

  @Test
  @DisplayName("an index is asked for again once it is old, and served old while it is down")
  void infoExpires() throws Exception {
    this.publishUpstream(INFO, info("1.0"));
    this.assertServed(INFO, info("1.0"));
    this.publishUpstream(INFO, info("1.1"));
    this.assertServed(INFO, info("1.0"));

    expire(this.cached("info/x-2fa"));
    this.down = true;
    this.assertServed(INFO, info("1.0"));

    this.down = false;
    this.assertServed(INFO, info("1.1"));
  }

  @Test
  @DisplayName("the gem of a version newer than the cached index is found")
  void newVersion() throws Exception {
    this.pull(INFO);
    this.publishUpstream(INFO, info("1.0") + line("1.1"));
    this.publishUpstream("/gems/x-2fa-1.1.gem", CONTENT);

    this.assertServed("/gems/x-2fa-1.1.gem", CONTENT);
    this.assertStatus("/gems/x-2fa-9.0.gem", 404);
  }

  @Test
  @DisplayName("HEAD of the repository sends an older gem to the compact index")
  void repositoryCheck() throws Exception {
    assertThat(this.check("/").getStatus()).isEqualTo(200);

    this.panel(patch(this.api("/proxy")).content("{\"proxyEnabled\":false}"));

    assertThat(this.check("/").getStatus()).isEqualTo(404);
  }

  @Test
  @DisplayName("HEAD answers what the upstream has without opening a file")
  void headOpensNoFile() throws Exception {
    for (final var path : List.of(VERSIONS, INFO, GEM, GEMSPEC)) {
      assertThat(this.check(path).getStatus()).as(path).isEqualTo(200);
    }

    assertThat(this.requests).containsExactly(INFO);
  }

  @Test
  @DisplayName("a gem nobody has is 404, and an upstream that is down is 502, not 404")
  void missingAndUnavailable() throws Exception {
    this.assertStatus("/info/absent", 404);
    this.assertStatus("/gems/absent-1.0.gem", 404);
    this.assertStatus("/quick/Marshal.4.8/absent-1.0.gemspec.rz", 404);

    this.down = true;
    this.assertStatus("/info/absent", 502);
    this.assertStatus(GEM, 502);
    this.assertStatus(GEMSPEC, 502);
    assertThat(this.pull(VERSIONS).getStatus()).isEqualTo(502);
  }

  @Test
  @DisplayName("a name that is none is not asked for upstream")
  void oddNames() throws Exception {
    this.assertStatus("/info/.hidden", 404);
    this.assertStatus("/info/a/b", 404);
    this.assertStatus("/gems/-a-1.0.gem", 404);
    this.assertStatus("/gems/nodash.gem", 404);
    assertThat(this.requests).isEmpty();
  }

  @Test
  @DisplayName("a gem that does not match its checksum is neither completed nor cached")
  void wrongGemIsRefused() throws Exception {
    this.publishUpstream(GEM, "bad-bytes");

    final var response = this.pull(GEM);

    assertThat(response.getStatus()).isEqualTo(502);
    assertThat(response.getContentAsByteArray()).isEmpty();
    assertThat(this.cachedGem()).doesNotExist();
  }

  @Test
  @DisplayName("a gem without a checksum is served but not cached")
  void gemWithoutChecksum() throws Exception {
    this.publishUpstream(INFO, "---\n1.0 |ruby:>= 3.0\n");

    this.assertServed(GEM, CONTENT);
    this.assertServed(GEM, CONTENT);

    assertThat(this.requests).containsExactly(INFO, GEM, GEM);
  }

  @Test
  @DisplayName("a published gem hides the upstream one, cached files and all, also when yanked")
  void publishedGemIsNotMixed() throws Exception {
    this.assertServed(GEM, CONTENT);
    awaitFile(this.cachedGem());
    this.push("x-2fa", "5.0.0");
    this.publishUpstream("/info/x", "---\n2fa-1.0 |checksum:" + DigestUtils.sha256Hex(CONTENT));
    this.requests.clear();

    this.assertOwnGemOnly("5.0.0");
    final var yanked =
        this.call(
            delete(this.url("/api/v1/gems/yank"))
                .param("gem_name", "x-2fa")
                .param("version", "5.0.0"));
    assertThat(yanked.getStatus()).as(yanked.getContentAsString()).isEqualTo(200);
    this.assertOwnGemOnly("-5.0.0");
    assertThat(this.requests).containsExactly(VERSIONS);
  }

  private void assertOwnGemOnly(final String version) throws Exception {
    assertThat(this.pull(INFO).getContentAsString()).doesNotContain("\n1.0 ");
    this.assertStatus(GEM, 404);
    this.assertStatus(NATIVE_GEM, 404);
    this.assertStatus(GEMSPEC, 404);
    assertThat(this.pull(VERSIONS).getContentAsString().lines())
        .filteredOn(line -> line.startsWith("x-2fa "))
        .singleElement()
        .asString()
        .startsWith("x-2fa " + version + " ");
    awaitFile(this.cachedVersions());
  }

  @Test
  @DisplayName("the first upstream that has a gem wins, and one that is removed is not used")
  void severalUpstreams() throws Exception {
    this.files.put("/second/info/x-2fa", "---\n9.0 |\n".getBytes(StandardCharsets.UTF_8));
    this.publishUpstream("/second/info/other", info("1.0"));
    this.publishUpstream("/second/versions", HEADER + "x-2fa 9.0 zz\nother 1.0 yy\n");
    this.panel(
        post(this.api("/proxies"))
            .content("{\"url\":\"%s/second\",\"active\":true}".formatted(this.origin())));

    this.assertServed(VERSIONS, UPSTREAM_VERSIONS + "other 1.0 yy\n");
    this.assertServed(INFO, info("1.0") + line("1.0-x86_64-linux-gnu"));
    this.assertServed("/info/other", info("1.0"));

    this.jdbcTemplate.update(
        "delete from proxy where repo_id = ? and url = ?", this.repo.getId(), this.origin());
    this.assertServed(INFO, "---\n9.0 |\n");
  }

  @Test
  @DisplayName("an upstream without a compact index leaves the gems of the repository")
  void withoutCompactIndex() throws Exception {
    this.files.remove(VERSIONS);
    this.push("mine", "2.0.0");

    assertThat(this.pull(VERSIONS).getContentAsString()).contains("\nmine 2.0.0 ");
  }

  @Test
  @DisplayName("an answer that is no index is an upstream that cannot answer")
  void loginPage() throws Exception {
    this.publishUpstream(VERSIONS, "<html>sign in</html>");

    assertThat(this.pull(VERSIONS).getStatus()).isEqualTo(502);
  }

  @Test
  @DisplayName("the other lists and yank never ask the upstream")
  void otherRoutesStayLocal() throws Exception {
    for (final var path :
        List.of("/names", "/specs.4.8.gz", "/latest_specs.4.8.gz", "/prerelease_specs.4.8.gz")) {
      this.assertStatus(path, 200);
    }
    assertThat(this.pull("/names").getContentAsString()).doesNotContain("x-2fa");
    assertThat(this.pull("/api/v1/dependencies?gems=x-2fa").getStatus()).isEqualTo(200);
    final var yank =
        this.call(
            delete(this.url("/api/v1/gems/yank"))
                .param("gem_name", "x-2fa")
                .param("version", "1.0"));
    assertThat(yank.getStatus()).isEqualTo(404);
    assertThat(this.requests).isEmpty();
  }

  @Test
  @DisplayName("without the cache every request goes to the upstream and nothing is stored")
  void withoutCache() throws Exception {
    this.panel(patch(this.api("/cache")).content("{\"cacheEnabled\":false}"));

    this.assertServed(VERSIONS, UPSTREAM_VERSIONS);
    assertThat(this.pull(VERSIONS).getHeader(HttpHeaders.ETAG)).isNull();
    this.assertServed(GEM, CONTENT);
    assertThat(this.pull(GEMSPEC).getStatus()).isEqualTo(200);

    assertThat(this.requests).containsExactly(VERSIONS, VERSIONS, INFO, GEM, INFO, GEMSPEC);
    assertThat(this.cached("")).doesNotExist();
  }

  @Test
  @DisplayName("an upstream that is switched off is not asked")
  void switchedOff() throws Exception {
    this.panel(patch(this.api("/proxy")).content("{\"proxyEnabled\":false}"));

    this.assertStatus(INFO, 404);
    this.assertStatus(GEM, 404);
    this.assertStatus(GEMSPEC, 404);
    assertThat(this.pull(VERSIONS).getContentAsString()).doesNotContain("x-2fa");
    assertThat(this.requests).isEmpty();
  }
}
