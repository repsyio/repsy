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
package io.repsy.protocols.npm.shared.proxy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sun.net.httpserver.HttpServer;
import io.repsy.libs.proxy.http.GuardedHttpClientProvider;
import io.repsy.libs.proxy.http.OutboundUrlValidator;
import io.repsy.libs.proxy.upstream.DigestMismatchException;
import io.repsy.libs.proxy.upstream.Upstream;
import io.repsy.libs.proxy.upstream.UpstreamClient;
import io.repsy.libs.proxy.upstream.UpstreamUnavailableException;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.Base64;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.zip.GZIPOutputStream;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.ObjectMapper;

@DisplayName("Reading a package from the upstream npm registries")
class NpmUpstreamClientTest {

  private static final String HOST = "127.0.0.1";
  private static final String PACKUMENT = "{\"name\":\"demo\",\"versions\":{\"1.0.0\":{}}}";
  private static final byte[] TARBALL = "tarball".getBytes(StandardCharsets.UTF_8);

  /** Every request: its path as it was sent, and its credentials. */
  private final List<String> requests = new CopyOnWriteArrayList<>();

  private final NpmUpstreamClient client =
      new NpmUpstreamClient(
          new UpstreamClient(
              new GuardedHttpClientProvider(new OutboundUrlValidator(List.of(HOST, "localhost")))),
          new ObjectMapper());
  private HttpServer server;

  @BeforeEach
  void setUp() throws IOException {
    this.server = HttpServer.create(new InetSocketAddress(InetAddress.getByName(HOST), 0), 0);
    this.server.start();
  }

  @AfterEach
  void tearDown() {
    this.server.stop(0);
  }

  private void answer(final String path, final int status, final byte[] body, final boolean gzip) {
    this.server.createContext(
        path,
        exchange -> {
          this.requests.add(
              exchange.getRequestURI().getRawPath()
                  + " "
                  + exchange.getRequestHeaders().getFirst("Authorization"));
          if (gzip) {
            exchange.getResponseHeaders().add("Content-Encoding", "gzip");
          }
          exchange.sendResponseHeaders(status, body.length == 0 ? -1 : body.length);
          exchange.getResponseBody().write(body);
          exchange.close();
        });
  }

  private void answer(final String path, final int status, final String body) {
    this.answer(path, status, body.getBytes(StandardCharsets.UTF_8), false);
  }

  private String url(final String host, final String path) {
    return "http://" + host + ":" + this.server.getAddress().getPort() + path;
  }

  private Upstream upstream(final String path, final @Nullable String username) {
    final var credentials =
        username == null ? null : new Upstream.Credentials(username, "test-only");
    return new Upstream(this.url(HOST, path), false, Duration.ofSeconds(5), credentials);
  }

  private static String basic(final String username) {
    final var pair = (username + ":test-only").getBytes(StandardCharsets.UTF_8);
    return "Basic " + Base64.getEncoder().encodeToString(pair);
  }

  private static byte[] hash(final String algorithm) throws Exception {
    return MessageDigest.getInstance(algorithm).digest(TARBALL);
  }

  private static String integrity(final String name, final String algorithm) throws Exception {
    return name + "-" + Base64.getEncoder().encodeToString(hash(algorithm));
  }

  @Test
  @DisplayName("the scope of a name is escaped, and a compressed answer is read")
  void scopedPackument() throws Exception {
    final var compressed = new ByteArrayOutputStream();
    try (var gzip = new GZIPOutputStream(compressed)) {
      gzip.write(PACKUMENT.getBytes(StandardCharsets.UTF_8));
    }
    this.answer("/npm/", 200, compressed.toByteArray(), true);

    final var packument =
        this.client.fetchPackument(List.of(this.upstream("/npm/", null)), "@acme/demo", true);

    assertThat(packument.orElseThrow()).containsEntry("name", "demo");
    assertThat(this.requests).containsExactly("/npm/@acme%2Fdemo null");
  }

  @Test
  @DisplayName("an upstream whose package was unpublished is passed over")
  void unpublishedPackage() throws Exception {
    this.answer("/a/", 200, "{\"name\":\"demo\",\"time\":{}}");
    this.answer("/b/", 200, PACKUMENT);
    final var first = List.of(this.upstream("/a", null));
    final var both = List.of(this.upstream("/a", null), this.upstream("/b", null));

    assertThat(this.client.fetchPackument(first, "demo", false)).isEmpty();
    assertThat(this.client.fetchPackument(both, "demo", false)).isPresent();
  }

  @Test
  @DisplayName("an answer that is no packument is a failure, not a missing package")
  void notAPackument() {
    this.answer("/a/", 200, "<html>sign in</html>");
    final var upstreams = List.of(this.upstream("/a", null));

    assertThatThrownBy(() -> this.client.fetchPackument(upstreams, "demo", false))
        .isInstanceOf(UpstreamUnavailableException.class);
  }

  @Test
  @DisplayName("a tarball is fetched with the credentials of the upstream that owns its address")
  void credentialsOfTheOwner() throws Exception {
    this.answer("/", 200, TARBALL, false);
    final var upstreams =
        List.of(
            this.upstream("/one", "first"),
            this.upstream("/two", "second"),
            this.upstream("/two/deep/", "third"));

    this.fetch(upstreams, this.url(HOST, "/two/demo.tgz"));
    this.fetch(upstreams, this.url(HOST, "/two/deep/demo.tgz"));
    this.fetch(upstreams, this.url(HOST, "/download/demo.tgz"));
    this.fetch(upstreams, this.url("localhost", "/two/demo.tgz"));

    assertThat(this.requests)
        .containsExactly(
            "/two/demo.tgz " + basic("second"),
            "/two/deep/demo.tgz " + basic("third"),
            "/download/demo.tgz " + basic("first"),
            "/two/demo.tgz null");
  }

  private void fetch(final List<Upstream> upstreams, final String url) throws Exception {
    final var tarball = this.client.fetchTarball(upstreams, Map.of("tarball", url)).orElseThrow();

    try (var content = tarball.content()) {
      assertThat(content.readAllBytes()).isEqualTo(TARBALL);
    }

    assertThat(tarball.length()).isEqualTo(TARBALL.length);
    assertThat(tarball.checked()).isFalse();
  }

  @Test
  @DisplayName("the strongest usable checksum of a version is checked")
  void checksums() throws Exception {
    this.answer("/", 200, TARBALL, false);
    final var sha1 = HexFormat.of().formatHex(hash("SHA-1"));
    final var wrong = "sha512-" + Base64.getEncoder().encodeToString(new byte[64]);

    this.assertAccepted(Map.of("integrity", integrity("sha512", "SHA-512"), "shasum", "ab"));
    this.assertAccepted(Map.of("integrity", integrity("sha384", "SHA-384") + "?opt"));
    this.assertAccepted(Map.of("integrity", "sha512-%%%", "shasum", sha1));
    this.assertAccepted(Map.of("shasum", sha1));
    this.assertRefused(Map.of("integrity", integrity("sha1", "SHA-1") + " " + wrong));
    this.assertRefused(Map.of("shasum", "ab".repeat(20)));
  }

  private NpmUpstreamTarball checked(final Map<String, String> checksums) throws Exception {
    final var dist = new HashMap<>(checksums);
    dist.put("tarball", this.url(HOST, "/demo.tgz"));
    final var tarball =
        this.client.fetchTarball(List.of(this.upstream("", null)), dist).orElseThrow();

    assertThat(tarball.checked()).isTrue();
    return tarball;
  }

  private void assertAccepted(final Map<String, String> checksums) throws Exception {
    try (var content = this.checked(checksums).content()) {
      assertThat(content.readAllBytes()).isEqualTo(TARBALL);
    }
  }

  private void assertRefused(final Map<String, String> checksums) throws Exception {
    try (var content = this.checked(checksums).content()) {
      assertThatThrownBy(content::readAllBytes).isInstanceOf(DigestMismatchException.class);
    }
  }

  @Test
  @DisplayName("a tarball without an upstream or an address is not there")
  void nothingToFetch() throws Exception {
    final var dist = Map.of("tarball", this.url(HOST, "/demo.tgz"));

    assertThat(this.client.fetchTarball(List.of(), dist)).isEmpty();
    assertThat(this.client.fetchTarball(List.of(this.upstream("", null)), Map.of())).isEmpty();
  }

  @ParameterizedTest
  @ValueSource(strings = {"http://a b/demo.tgz", "http:///demo.tgz", "file:///etc/passwd", "x"})
  @DisplayName("a tarball at an unusable address is a failure")
  void unusableAddress(final String url) {
    final var upstreams = List.of(this.upstream("", null));
    final var dist = Map.of("tarball", url);

    assertThatThrownBy(() -> this.client.fetchTarball(upstreams, dist))
        .isInstanceOf(UpstreamUnavailableException.class);
  }

  /** The document with so many spaces in it, small on the wire. */
  private static byte[] padded(final String start, final int megabytes, final String end)
      throws IOException {
    final var compressed = new ByteArrayOutputStream();
    final var spaces = " ".repeat(1024 * 1024).getBytes(StandardCharsets.UTF_8);
    try (var gzip = new GZIPOutputStream(compressed)) {
      gzip.write(start.getBytes(StandardCharsets.UTF_8));
      for (var i = 0; i < megabytes; i++) {
        gzip.write(spaces);
      }
      gzip.write(end.getBytes(StandardCharsets.UTF_8));
    }
    return compressed.toByteArray();
  }

  @Test
  @DisplayName("a packument that inflates above the limit is an upstream that cannot answer")
  void oversizedPackument() throws Exception {
    this.answer("/a/", 200, padded("{\"versions\":", 129, "{\"1.0.0\":{}}}"), true);
    final var upstreams = List.of(this.upstream("/a", null));

    assertThatThrownBy(() -> this.client.fetchPackument(upstreams, "demo", false))
        .isInstanceOf(UpstreamUnavailableException.class)
        .rootCause()
        .hasMessageContaining("more than");
  }
}
