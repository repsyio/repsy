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
package io.repsy.os.server.protocols.cargo.protocol;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.head;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.repsy.os.AbstractIT;
import io.repsy.os.shared.repo.entities.Repo;
import io.repsy.os.shared.repo.services.RepoTxService;
import io.repsy.os.shared.user.entities.UserRole;
import io.repsy.protocols.cargo.shared.storage.services.CargoStorageService;
import io.repsy.protocols.shared.repo.dtos.RepoType;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream;
import org.apache.commons.compress.compressors.gzip.GzipCompressorOutputStream;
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
 * RPS-2995: a crate is read through a Cargo proxy repository. The upstream names its crates with a
 * {@code dl} template of its own, as crates.io does.
 */
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@DisplayName("A Cargo proxy repository")
class CargoProxyIT extends AbstractIT {

  private static final String INDEX = "/my/-c/my-crate";
  private static final String CONFIG = "/config.json";
  private static final String FILE = "/files/my-crate-1.0.0.crate";
  private static final String CRATE = "/api/v1/crates/my-crate/1.0.0/download";
  private static final String ABSENT_VERSION = "/api/v1/crates/my-crate/9.0.0/download";
  private static final String CONTENT = "crate-bytes";

  @Autowired private RepoTxService repoTxService;
  @Autowired private CargoStorageService cargoStorageService;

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
    this.files.put(INDEX, line("1.0.0"));
    this.files.put(
        CONFIG, "{\"dl\":\"%s/files/{crate}-{version}.crate\"}".formatted(this.origin()));
    this.files.put(FILE, CONTENT);

    final var name = uniqueRepoName("cargo-proxy");
    this.cargoStorageService.createRepo(
        this.repoTxService.createRepo(name, RepoType.CARGO, false, null).getId());
    this.repo = this.repoRepository.findByName(name).orElseThrow();
    this.adminId =
        this.userTxService
            .create(uniqueUsername("cargo-admin"), UserRole.ADMIN, VALID_PASSWORD_HASH)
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

  /** The index line of a version whose file is {@link #CONTENT}, with a field Repsy ignores. */
  private static String line(final String version) throws Exception {
    final var checksum =
        MessageDigest.getInstance("SHA-256").digest(CONTENT.getBytes(StandardCharsets.UTF_8));

    return ("{\"name\":\"my-crate\",\"vers\":\"%s\",\"deps\":[],\"cksum\":\"%s\",\"features\":{},"
            + "\"yanked\":false,\"pubtime\":\"2026-01-01T00:00:00Z\"}\n")
        .formatted(version, HexFormat.of().formatHex(checksum));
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

  private void assertServed(final String path, final String content) throws Exception {
    final var response = this.pull(path);

    assertThat(response.getStatus()).isEqualTo(200);
    assertThat(response.getContentAsString()).isEqualTo(content);
  }

  private void assertStatus(final String path, final int status) throws Exception {
    assertThat(this.pull(path).getStatus()).as("GET " + path).isEqualTo(status);
    assertThat(this.check(path).getStatus()).as("HEAD " + path).isEqualTo(status);
  }

  private Path cached(final String path) {
    return storageDirOf(this.repo).resolve(".proxy-cache").resolve(path);
  }

  private Path cachedCrate() {
    return this.cached("crates/my-crate/1.0.0.crate");
  }

  private void expireIndex() throws IOException {
    Files.setLastModifiedTime(
        this.cached("index/my-crate"), FileTime.from(Instant.now().minus(Duration.ofHours(1))));
  }

  @Test
  @DisplayName("the index is served as the upstream wrote it, and config.json names this registry")
  void indexIsServed() throws Exception {
    this.assertServed(INDEX, line("1.0.0"));

    assertThat(this.pull(INDEX).getContentType()).startsWith(MediaType.TEXT_PLAIN_VALUE);
    assertThat(this.pull(CONFIG).getContentAsString())
        .doesNotContain(this.origin())
        .contains(this.url("/api/v1/crates/{crate}/{version}/download"));
  }

  @Test
  @DisplayName("a crate is read from the upstream once, then from the cache, even when it is down")
  void crateIsCached() throws Exception {
    this.assertServed(INDEX, line("1.0.0"));
    this.assertServed(CRATE, CONTENT);
    await().atMost(Duration.ofSeconds(10)).until(() -> Files.exists(this.cachedCrate()));

    this.down = true;
    this.assertServed(INDEX, line("1.0.0"));
    this.assertServed(CRATE, CONTENT);
    assertThat(this.check(CRATE).getHeader(HttpHeaders.CONTENT_LENGTH))
        .isEqualTo(String.valueOf(CONTENT.length()));

    assertThat(this.requests).containsExactly(INDEX, CONFIG, FILE);
  }

  @Test
  @DisplayName("an index is asked for again once it is old, and served old while it is down")
  void indexExpires() throws Exception {
    this.assertServed(INDEX, line("1.0.0"));
    final var both = line("1.0.0") + line("1.1.0");
    this.files.put(INDEX, both);
    this.assertServed(INDEX, line("1.0.0"));

    this.expireIndex();
    this.down = true;
    this.assertServed(INDEX, line("1.0.0"));

    this.down = false;
    this.assertServed(INDEX, both);
  }

  @Test
  @DisplayName("the crate of a version newer than the cached index is found")
  void newVersion() throws Exception {
    this.assertServed(INDEX, line("1.0.0"));
    this.files.put(INDEX, line("1.0.0") + line("1.1.0"));
    this.files.put("/files/my-crate-1.1.0.crate", CONTENT);

    this.assertServed("/api/v1/crates/my-crate/1.1.0/download", CONTENT);
    this.assertStatus(ABSENT_VERSION, 404);
  }

  @Test
  @DisplayName("HEAD answers what the upstream has without opening a crate")
  void headOpensNoFile() throws Exception {
    assertThat(this.check(INDEX).getStatus()).isEqualTo(200);
    final var crate = this.check(CRATE);

    assertThat(crate.getStatus()).isEqualTo(200);
    assertThat(crate.getHeader(HttpHeaders.CONTENT_LENGTH)).isNull();
    assertThat(this.requests).doesNotContain(FILE);
  }

  @Test
  @DisplayName("a crate nobody has is 404, and an upstream that is down is 502, not 404")
  void missingAndUnavailable() throws Exception {
    this.assertStatus("/ab/se/absent", 404);
    this.assertStatus("/api/v1/crates/absent/1.0.0/download", 404);

    this.down = true;
    this.assertStatus("/ab/se/absent", 502);
    this.assertStatus(CRATE, 502);
  }

  @Test
  @DisplayName("a name or version that is none is not asked for upstream")
  void oddNames() throws Exception {
    this.assertStatus("/my/.c/my.crate", 404);
    this.assertStatus("/api/v1/crates/my.crate/1.0.0/download", 404);
    this.assertStatus("/api/v1/crates/my-crate/.1/download", 404);
    assertThat(this.requests).isEmpty();
  }

  @Test
  @DisplayName("a crate that does not match its checksum is neither completed nor cached")
  void wrongCrateIsRefused() throws Exception {
    this.files.put(FILE, "poison-byte");

    final var response = this.pull(CRATE);

    assertThat(response.getStatus()).isEqualTo(502);
    assertThat(response.getContentAsByteArray()).isEmpty();
    assertThat(this.cachedCrate()).doesNotExist();
  }

  @Test
  @DisplayName("a published crate hides the upstream one, however its name is spelled")
  void publishedCrateIsNotMixed() throws Exception {
    this.assertServed(INDEX, line("1.0.0"));
    final var published =
        this.call(put(this.url("/api/v1/crates/new")).content(publishBody("My_Crate", "5.0.0")));
    assertThat(published.getStatus()).as(published.getContentAsString()).isEqualTo(200);
    this.requests.clear();

    assertThat(this.pull(INDEX).getContentAsString())
        .contains("\"vers\":\"5.0.0\"")
        .doesNotContain("1.0.0");
    this.assertStatus(CRATE, 404);
    this.assertStatus("/api/v1/crates/MY_crate/1.0.0/download", 404);
    assertThat(this.requests).isEmpty();
  }

  private static byte[] publishBody(final String name, final String version) throws IOException {
    final var metadata =
        ("{\"name\":\"%s\",\"vers\":\"%s\",\"deps\":[],\"features\":{},\"authors\":[],"
                + "\"description\":\"RPS-2995 fixture\",\"license\":\"MIT\"}")
            .formatted(name, version)
            .getBytes(StandardCharsets.UTF_8);
    final var archive = new ByteArrayOutputStream();

    try (var tar = new TarArchiveOutputStream(new GzipCompressorOutputStream(archive))) {
      final var manifest = "[package]\nname = \"%s\"\n".formatted(name);
      final var entry = new TarArchiveEntry(name + "-" + version + "/Cargo.toml");
      entry.setSize(manifest.length());
      tar.putArchiveEntry(entry);
      tar.write(manifest.getBytes(StandardCharsets.UTF_8));
      tar.closeArchiveEntry();
    }

    return ByteBuffer.allocate(2 * Integer.BYTES + metadata.length + archive.size())
        .order(ByteOrder.LITTLE_ENDIAN)
        .putInt(metadata.length)
        .put(metadata)
        .putInt(archive.size())
        .put(archive.toByteArray())
        .array();
  }

  @Test
  @DisplayName("search and yank never ask the upstream")
  void otherRoutesStayLocal() throws Exception {
    assertThat(this.pull("/api/v1/crates?q=my-crate").getContentAsString())
        .doesNotContain("my-crate");
    assertThat(this.call(delete(this.url("/api/v1/crates/my-crate/1.0.0/yank"))).getStatus())
        .isEqualTo(404);
    assertThat(this.requests).isEmpty();
  }

  @Test
  @DisplayName("without the cache every request goes to the upstream and nothing is stored")
  void withoutCache() throws Exception {
    this.panel(patch(this.api("/cache")).content("{\"cacheEnabled\":false}"));

    this.assertServed(INDEX, line("1.0.0"));
    this.assertServed(CRATE, CONTENT);
    assertThat(this.pull(ABSENT_VERSION).getStatus()).isEqualTo(404);

    assertThat(this.requests).containsExactly(INDEX, CONFIG, INDEX, CONFIG, FILE, INDEX, CONFIG);
    assertThat(this.cached("")).doesNotExist();
  }

  @Test
  @DisplayName("an upstream that is switched off is not asked")
  void switchedOff() throws Exception {
    this.panel(patch(this.api("/proxy")).content("{\"proxyEnabled\":false}"));

    this.assertStatus(INDEX, 404);
    this.assertStatus(CRATE, 404);
    assertThat(this.requests).isEmpty();
  }
}
