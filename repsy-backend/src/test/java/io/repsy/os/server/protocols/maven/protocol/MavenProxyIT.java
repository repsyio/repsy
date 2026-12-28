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
package io.repsy.os.server.protocols.maven.protocol;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.head;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.sun.net.httpserver.HttpServer;
import io.repsy.os.AbstractIT;
import io.repsy.os.shared.repo.entities.Repo;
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
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/** RPS-2977: a Maven build resolves through a proxy repository. */
@DisplayName("A Maven proxy repository")
class MavenProxyIT extends AbstractIT {

  private static final String JAR = "org/example/lib/1.0/lib-1.0.jar";
  private static final String METADATA = "org/example/lib/maven-metadata.xml";
  private static final String CACHE = ".proxy-cache";

  private final Map<String, String> files = new ConcurrentHashMap<>();
  private final List<String> requests = new CopyOnWriteArrayList<>();
  private HttpServer upstream;
  private Repo repo;
  private volatile boolean down;

  @BeforeEach
  void setUp() throws Exception {
    this.upstream =
        HttpServer.create(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0);
    this.upstream.createContext(
        "/maven2/",
        exchange -> {
          final var path = exchange.getRequestURI().getPath().substring("/maven2/".length());
          this.requests.add(path);
          final var content = this.files.get(path);
          final int status = this.down ? 503 : content == null ? 404 : 200;
          final var body = status == 200 ? content.getBytes(StandardCharsets.UTF_8) : new byte[0];
          exchange.sendResponseHeaders(status, body.length == 0 ? -1 : body.length);
          exchange.getResponseBody().write(body);
          exchange.close();
        });
    this.upstream.start();

    this.repo = this.seedRepo(RepoType.MAVEN, uniqueRepoName("mvn-proxy"));
    this.panel(
        post(this.api("/proxies"))
            .content(
                "{\"url\":\"http://127.0.0.1:%d/maven2\",\"active\":true}"
                    .formatted(this.upstream.getAddress().getPort())));
    this.panel(patch(this.api("/proxy")).content("{\"proxyEnabled\":true}"));
    this.panel(patch(this.api("/cache")).content("{\"cacheEnabled\":true}"));
  }

  @AfterEach
  void tearDown() {
    this.upstream.stop(0);
  }

  private String api(final String suffix) {
    return "/api/repos/" + this.repo.getName() + suffix;
  }

  private void panel(final MockHttpServletRequestBuilder request) throws Exception {
    this.perform(
            request
                .header(HttpHeaders.AUTHORIZATION, this.adminBearerToken())
                .contentType(MediaType.APPLICATION_JSON))
        .andExpect(status().is2xxSuccessful());
  }

  private MockHttpServletResponse download(final String path) throws Exception {
    return this.mockMvc
        .perform(get("/" + this.repo.getName() + "/" + path).with(protocolPort()))
        .andReturn()
        .getResponse();
  }

  private void assertServed(final String path, final String content) throws Exception {
    final var response = this.download(path);

    assertThat(response.getStatus()).isEqualTo(200);
    assertThat(response.getContentAsString()).isEqualTo(content);
  }

  private Path cached(final String path) {
    return storageDirOf(this.repo).resolve(CACHE).resolve(path);
  }

  private void age(final String path) throws IOException {
    Files.setLastModifiedTime(
        this.cached(path), FileTime.from(Instant.now().minus(Duration.ofHours(1))));
  }

  private static String sha1(final String content) throws Exception {
    return HexFormat.of()
        .formatHex(
            MessageDigest.getInstance("SHA-1").digest(content.getBytes(StandardCharsets.UTF_8)));
  }

  @Test
  @DisplayName(
      "a release is read from the upstream once, then from the cache, even when it is down")
  void releaseIsCached() throws Exception {
    this.files.put(JAR, "jar-bytes");

    this.assertServed(JAR, "jar-bytes");
    this.age(JAR);
    this.down = true;
    this.assertServed(JAR, "jar-bytes");

    assertThat(this.requests).containsExactly(JAR);
  }

  @Test
  @DisplayName("what the repository holds wins over the upstream")
  void localFileWins() throws Exception {
    this.files.put(JAR, "upstream");
    final var local = storageDirOf(this.repo).resolve(JAR);
    Files.createDirectories(local.getParent());
    Files.writeString(local, "local");

    this.assertServed(JAR, "local");
    assertThat(this.requests).isEmpty();
  }

  @Test
  @DisplayName("a file nobody has is 404, and an upstream that is down is 502, not 404")
  void missingAndUnavailable() throws Exception {
    assertThat(this.download(JAR).getStatus()).isEqualTo(404);

    this.down = true;
    assertThat(this.download(JAR).getStatus()).isEqualTo(502);
    final var headRequest = head("/" + this.repo.getName() + "/" + JAR).with(protocolPort());
    assertThat(this.mockMvc.perform(headRequest).andReturn().getResponse().getStatus())
        .isEqualTo(502);
  }

  @Test
  @DisplayName(
      "metadata is asked for again once it is old, and served old while the upstream is down")
  void metadataExpires() throws Exception {
    this.files.put(METADATA, "one");
    this.assertServed(METADATA, "one");

    this.files.put(METADATA, "two");
    this.assertServed(METADATA, "one");
    this.age(METADATA);
    this.assertServed(METADATA, "two");

    this.age(METADATA);
    this.down = true;
    this.assertServed(METADATA, "two");
  }

  @Test
  @DisplayName("the checksum of metadata belongs to the copy that is served")
  void checksumMatchesTheCachedMetadata() throws Exception {
    this.files.put(METADATA, "one");
    this.assertServed(METADATA, "one");
    this.files.put(METADATA, "two");
    this.files.put(METADATA + ".sha1", sha1("two"));

    this.assertServed(METADATA + ".sha1", sha1("one"));
    assertThat(this.download("org/example/none/maven-metadata.xml.sha1").getStatus())
        .isEqualTo(404);
  }

  @Test
  @DisplayName("without the cache every request goes to the upstream and nothing is stored")
  void withoutCache() throws Exception {
    this.panel(patch(this.api("/cache")).content("{\"cacheEnabled\":false}"));
    this.files.put(JAR, "jar-bytes");

    this.assertServed(JAR, "jar-bytes");
    this.assertServed(JAR, "jar-bytes");
    assertThat(this.download("org/example/none.jar").getStatus()).isEqualTo(404);

    assertThat(this.requests).containsExactly(JAR, JAR, "org/example/none.jar");
    assertThat(this.cached(JAR)).doesNotExist();
  }

  @Test
  @DisplayName("a HEAD is answered with the length of the file")
  void headHasTheLength() throws Exception {
    this.files.put(JAR, "jar-bytes");

    this.mockMvc
        .perform(head("/" + this.repo.getName() + "/" + JAR).with(protocolPort()))
        .andExpect(status().isOk())
        .andExpect(
            result ->
                assertThat(result.getResponse().getHeader(HttpHeaders.CONTENT_LENGTH))
                    .isEqualTo("9"));
  }

  @Test
  @DisplayName("a directory is not asked for upstream")
  void directoriesAreLocal() throws Exception {
    this.download("org/example/");

    assertThat(this.requests).isEmpty();
  }

  @Test
  @DisplayName("the cache is not a path of the repository and shows in no listing")
  void cacheIsHidden() throws Exception {
    this.files.put(JAR, "jar-bytes");
    this.assertServed(JAR, "jar-bytes");

    assertThat(this.download(CACHE + "/" + JAR).getStatus()).isEqualTo(404);
    final var upload =
        put("/" + this.repo.getName() + "/" + CACHE + "/" + JAR)
            .with(protocolPort())
            .header(HttpHeaders.AUTHORIZATION, this.adminProtocolBearerToken())
            .content("poison");
    assertThat(this.mockMvc.perform(upload).andReturn().getResponse().getStatus()).isEqualTo(404);
    assertThat(this.cached(JAR)).hasContent("jar-bytes");
    assertThat(this.download("").getContentAsString()).doesNotContain(CACHE);
    this.perform(
            get(this.api("/contents?path=/"))
                .header(HttpHeaders.AUTHORIZATION, this.adminBearerToken()))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$[?(@.name == '%s')]".formatted(CACHE)).isEmpty());
  }

  @Test
  @DisplayName("the cache is counted, browsed and cleared, and read again afterwards")
  void cacheIsManaged() throws Exception {
    this.files.put(JAR, "jar-bytes");
    this.assertServed(JAR, "jar-bytes");

    this.perform(
            get(this.api("/cache/stats"))
                .header(HttpHeaders.AUTHORIZATION, this.adminBearerToken()))
        .andExpect(jsonPath("$.totalSize").value(9))
        .andExpect(jsonPath("$.filesCount").value(1));
    this.perform(
            get(this.api("/cache/browse?path=/org/example/lib/1.0"))
                .header(HttpHeaders.AUTHORIZATION, this.adminBearerToken()))
        .andExpect(jsonPath("$[0].name").value("lib-1.0.jar"));

    this.panel(delete(this.api("/cache")));
    await().atMost(Duration.ofSeconds(10)).until(() -> Files.notExists(this.cached(JAR)));

    this.assertServed(JAR, "jar-bytes");
    assertThat(this.requests).containsExactly(JAR, JAR);
  }

  @Test
  @DisplayName("an upstream that is switched off is not asked")
  void switchedOff() throws Exception {
    this.files.put(JAR, "jar-bytes");
    this.panel(patch(this.api("/proxy")).content("{\"proxyEnabled\":false}"));

    assertThat(this.download(JAR).getStatus()).isEqualTo(404);
    assertThat(this.requests).isEmpty();
  }
}
