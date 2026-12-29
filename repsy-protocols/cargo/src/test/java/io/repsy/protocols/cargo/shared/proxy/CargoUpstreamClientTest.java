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
package io.repsy.protocols.cargo.shared.proxy;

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
import java.util.HexFormat;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.zip.GZIPOutputStream;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.ObjectMapper;

@DisplayName("Reading a crate from the upstream Cargo registries")
class CargoUpstreamClientTest {

  private static final String HOST = "127.0.0.1";
  private static final String LINE = "{\"name\":\"demo\",\"vers\":\"1.0.0\",\"pubtime\":\"x\"}\n";
  private static final String CONFIG = "{\"dl\":\"https://files.test/crates\"}";
  private static final byte[] CRATE = "crate-bytes".getBytes(StandardCharsets.UTF_8);

  /** Every request: its path as it was sent, and its credentials. */
  private final List<String> requests = new CopyOnWriteArrayList<>();

  private final CargoUpstreamClient client =
      new CargoUpstreamClient(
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

  private static String checksum() throws Exception {
    return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(CRATE));
  }

  private CargoUpstreamCrate find(final String template, final String line, final String version) {
    return this.client.findCrate(new CargoUpstreamIndex(template, line), version).orElseThrow();
  }

  @Test
  @DisplayName("an index is read as it is, compressed or not, with the dl of its registry")
  void indexIsRead() throws Exception {
    final var compressed = new ByteArrayOutputStream();
    try (var gzip = new GZIPOutputStream(compressed)) {
      gzip.write(LINE.getBytes(StandardCharsets.UTF_8));
    }
    this.answer("/index/de/mo/demo", 200, compressed.toByteArray(), true);
    this.answer("/index/config.json", 200, CONFIG);

    final var index = this.client.fetchIndex(List.of(this.upstream("/index/", "ann")), "demo");

    assertThat(index).contains(new CargoUpstreamIndex("https://files.test/crates", LINE));
    assertThat(this.requests)
        .containsExactly("/index/de/mo/demo " + basic("ann"), "/index/config.json " + basic("ann"));
  }

  @Test
  @DisplayName("an upstream without the crate, or with an empty index, is passed over")
  void absentIndex() throws Exception {
    this.answer("/a/", 404, "");
    this.answer("/b/", 200, "\n");
    this.answer("/c/de/mo/demo", 200, LINE);
    this.answer("/c/config.json", 200, CONFIG);
    final var without = List.of(this.upstream("/a", null), this.upstream("/b", null));
    final var with =
        List.of(this.upstream("/a", null), this.upstream("/b", null), this.upstream("/c", null));

    assertThat(this.client.fetchIndex(without, "demo")).isEmpty();
    assertThat(this.client.fetchIndex(with, "demo")).isPresent();
  }

  @Test
  @DisplayName("an answer that is no index is a failure, not a missing crate")
  void notAnIndex() {
    this.answer("/a/", 200, "<html>sign in</html>");
    final var upstreams = List.of(this.upstream("/a", null));

    assertThatThrownBy(() -> this.client.fetchIndex(upstreams, "demo"))
        .isInstanceOf(UpstreamUnavailableException.class);
  }

  @ParameterizedTest(name = "{0}")
  @ValueSource(strings = {"{}", "{\"dl\":\"a b\"}", "<html>"})
  @DisplayName("a registry without a usable dl is a failure")
  void unusableConfig(final String config) {
    this.answer("/a/de/mo/demo", 200, LINE);
    this.answer("/a/config.json", 200, config);
    final var upstreams = List.of(this.upstream("/a", null));

    assertThatThrownBy(() -> this.client.fetchIndex(upstreams, "demo"))
        .isInstanceOf(UpstreamUnavailableException.class);
  }

  @ParameterizedTest(name = "{0} is {1}")
  @CsvSource({"a,1/a", "ab,2/ab", "abc,3/a/abc", "cfg-if,cf/g-/cfg-if"})
  @DisplayName("an index file is asked for at the path its name gives")
  void indexPaths(final String crateName, final String path) throws Exception {
    this.answer("/", 404, "");

    assertThat(this.client.fetchIndex(List.of(this.upstream("", null)), crateName)).isEmpty();
    assertThat(this.requests).containsExactly("/" + path + " null");
  }

  @ParameterizedTest(name = "{0}")
  @CsvSource({
    "https://f.test/crates,https://f.test/crates/MyCrate/1.0.0/download",
    "https://f.test/crates/,https://f.test/crates/MyCrate/1.0.0/download",
    "https://f.test/{crate}-{version}.crate,https://f.test/MyCrate-1.0.0.crate",
    "https://f.test/{prefix}/{crate},https://f.test/My/Cr/MyCrate",
    "https://f.test/{lowerprefix}/{crate},https://f.test/my/cr/MyCrate",
    "https://f.test/{sha256-checksum},https://f.test/abc",
  })
  @DisplayName("the address of a crate is that of the dl template, with the name of the index")
  void downloadAddress(final String template, final String url) {
    final var line = "{\"name\":\"MyCrate\",\"vers\":\"1.0.0\",\"cksum\":\"abc\"}";

    assertThat(this.find(template, line, "1.0.0")).isEqualTo(new CargoUpstreamCrate(url, null));
  }

  @Test
  @DisplayName("a version is found by its exact number, past a line that cannot be read")
  void findVersion() throws Exception {
    final var index =
        "1.0.0 no json\n"
            + "{\"name\":\"demo\",\"vers\":\"1.0.0-rc\"}\n"
            + "{\"name\":\"demo\",\"vers\":\"1.0.0\",\"cksum\":\"%s\"}\n".formatted(checksum());

    final var found = this.find("https://f.test/{version}", index, "1.0.0");

    assertThat(found)
        .isEqualTo(new CargoUpstreamCrate("https://f.test/1.0.0", "sha256:" + checksum()));
    assertThat(this.client.findCrate(new CargoUpstreamIndex("x", index), "2.0.0")).isEmpty();
  }

  @Test
  @DisplayName("an index is the same after it was cached")
  void cachedForm() {
    final var index = new CargoUpstreamIndex("https://f.test", LINE + LINE);

    assertThat(CargoUpstreamIndex.parse(index.toText())).isEqualTo(index);
    assertThat(CargoUpstreamIndex.parse("https://f.test").content()).isEmpty();
  }

  @Test
  @DisplayName("a crate is checked, and gets the credentials of its own origin only")
  void crateIsFetched() throws Exception {
    this.answer("/", 200, CRATE, false);
    final var upstreams = List.of(this.upstream("/index", "ann"));
    final var digest = "sha256:" + checksum();

    final var own =
        this.client.fetchCrate(
            upstreams, new CargoUpstreamCrate(this.url(HOST, "/index/dl"), digest));
    final var other =
        this.client.fetchCrate(
            upstreams, new CargoUpstreamCrate(this.url("localhost", "/dl"), null));

    try (var checked = own.orElseThrow().content();
        var unchecked = other.orElseThrow().content()) {
      assertThat(checked.readAllBytes()).isEqualTo(CRATE);
      assertThat(unchecked.readAllBytes()).isEqualTo(CRATE);
    }
    assertThat(own.orElseThrow().checked()).isTrue();
    assertThat(own.orElseThrow().length()).isEqualTo(CRATE.length);
    assertThat(other.orElseThrow().checked()).isFalse();
    assertThat(this.requests).containsExactly("/index/dl " + basic("ann"), "/dl null");
  }

  @Test
  @DisplayName("a crate that does not match its checksum fails while it is read")
  void wrongCrate() throws Exception {
    this.answer("/dl", 200, "other-bytes".getBytes(StandardCharsets.UTF_8), false);
    final var crate = new CargoUpstreamCrate(this.url(HOST, "/dl"), "sha256:" + checksum());

    final var file = this.client.fetchCrate(List.of(this.upstream("", null)), crate).orElseThrow();

    try (var content = file.content()) {
      assertThatThrownBy(content::readAllBytes).isInstanceOf(DigestMismatchException.class);
    }
  }

  @Test
  @DisplayName("a crate that is gone is absent, one that cannot be asked for is a failure")
  void crateFailures() throws Exception {
    this.answer("/gone", 404, "");
    this.answer("/down", 503, "");
    final var upstreams = List.of(this.upstream("", null));
    final var gone = new CargoUpstreamCrate(this.url(HOST, "/gone"), null);
    final var down = new CargoUpstreamCrate(this.url(HOST, "/down"), null);
    final var unusable = new CargoUpstreamCrate("no url", null);

    assertThat(this.client.fetchCrate(upstreams, gone)).isEmpty();
    assertThat(this.client.fetchCrate(List.of(), down)).isEmpty();
    assertThatThrownBy(() -> this.client.fetchCrate(upstreams, down))
        .isInstanceOf(UpstreamUnavailableException.class);
    assertThatThrownBy(() -> this.client.fetchCrate(upstreams, unusable))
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
  @DisplayName("an index that inflates above the limit is an upstream that cannot answer")
  void oversizedIndex() throws Exception {
    this.answer("/a/de/mo/demo", 200, padded(LINE, 17, LINE), true);
    this.answer("/a/config.json", 200, CONFIG);
    final var upstreams = List.of(this.upstream("/a", null));

    assertThatThrownBy(() -> this.client.fetchIndex(upstreams, "demo"))
        .isInstanceOf(UpstreamUnavailableException.class)
        .rootCause()
        .hasMessageContaining("more than");
  }
}
