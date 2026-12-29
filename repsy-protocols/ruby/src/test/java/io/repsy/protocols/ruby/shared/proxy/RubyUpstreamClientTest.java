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
package io.repsy.protocols.ruby.shared.proxy;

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
import java.time.Duration;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.zip.DeflaterOutputStream;
import java.util.zip.GZIPOutputStream;
import org.apache.commons.codec.digest.DigestUtils;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.core.io.ByteArrayResource;

@DisplayName("The client of the upstream RubyGems registries")
class RubyUpstreamClientTest {

  private static final String HOST = "127.0.0.1";
  private static final String INFO = "---\n1.0 |checksum:x\n";
  private static final String VERSIONS = "created_at: 2026-01-01\n---\nrack 1.0 aa\n";
  private static final byte[] GEM = "gem-bytes".getBytes(StandardCharsets.UTF_8);
  private static final byte[] GEMSPEC = {4, 8, 1, 2, 3};

  /** Every request: its path and its credentials. */
  private final List<String> requests = new CopyOnWriteArrayList<>();

  private final RubyUpstreamClient client =
      new RubyUpstreamClient(
          new UpstreamClient(
              new GuardedHttpClientProvider(new OutboundUrlValidator(List.of(HOST)))));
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

  /** The file as rubygems.org answers it: any range, and the digest of all of it. */
  private void answerRanges(final String content, final @Nullable String digest) {
    this.server.createContext(
        "/versions",
        exchange -> {
          final var range = exchange.getRequestHeaders().getFirst("Range");
          final var start =
              Integer.parseInt(range.substring("bytes=".length(), range.length() - 1));
          final var all = content.getBytes(StandardCharsets.UTF_8);
          final var body = Arrays.copyOfRange(all, Math.min(start, all.length), all.length);
          if (digest != null) {
            exchange.getResponseHeaders().add("Repr-Digest", "sha-256=\"" + digest + "\"");
          }
          exchange.sendResponseHeaders(206, body.length == 0 ? -1 : body.length);
          exchange.getResponseBody().write(body);
          exchange.close();
        });
  }

  private Upstream upstream(final String path, final @Nullable String username) {
    final var credentials =
        username == null ? null : new Upstream.Credentials(username, "test-only");
    return new Upstream(
        "http://" + HOST + ":" + this.server.getAddress().getPort() + path,
        false,
        Duration.ofSeconds(5),
        credentials);
  }

  private RubyUpstreamGem gem(final String path, final @Nullable String digest) {
    return new RubyUpstreamGem("rack", this.upstream(path, null).url(), "rack-1.0", digest);
  }

  private static byte[] deflate(final byte[] bytes) throws IOException {
    final var out = new ByteArrayOutputStream();
    try (var deflate = new DeflaterOutputStream(out)) {
      deflate.write(bytes);
    }
    return out.toByteArray();
  }

  @Test
  @DisplayName("an index is read as it is, compressed or not, and names its upstream")
  void infoIsRead() throws IOException {
    final var compressed = new ByteArrayOutputStream();
    try (var gzip = new GZIPOutputStream(compressed)) {
      gzip.write(INFO.getBytes(StandardCharsets.UTF_8));
    }
    this.answer("/a/info/rack", 200, compressed.toByteArray(), true);
    final var upstream = this.upstream("/a/", "ann");

    assertThat(this.client.fetchInfo(List.of(upstream), "rack"))
        .contains(new RubyUpstreamInfo("rack", upstream.url(), INFO));
    assertThat(this.requests)
        .containsExactly(
            "/a/info/rack Basic "
                + Base64.getEncoder()
                    .encodeToString("ann:test-only".getBytes(StandardCharsets.UTF_8)));
  }

  @Test
  @DisplayName("an upstream without the gem is passed over")
  void absentInfo() throws IOException {
    this.answer("/a/", 404, "");
    this.answer("/b/info/rack", 200, INFO);
    final var absent = this.upstream("/a", null);
    final var present = this.upstream("/b", null);

    assertThat(this.client.fetchInfo(List.of(absent), "rack")).isEmpty();
    assertThat(this.client.fetchInfo(List.of(absent, present), "rack")).isPresent();
  }

  @ParameterizedTest(name = "{0}")
  @ValueSource(strings = {"<html>sign in</html>", ""})
  @DisplayName("an answer that is no index is a failure, not a missing gem")
  void notAnIndex(final String body) {
    this.answer("/", 200, body);
    final var upstream = this.upstream("", null);
    final var upstreams = List.of(upstream);

    assertThatThrownBy(() -> this.client.fetchInfo(upstreams, "rack"))
        .isInstanceOf(UpstreamUnavailableException.class);
    assertThatThrownBy(() -> this.client.fetchVersions(upstream)).isInstanceOf(IOException.class);
  }

  @Test
  @DisplayName("an index above the limit is an upstream that cannot answer")
  void oversizedInfo() {
    this.answer("/info/rack", 200, INFO + " ".repeat(16 * 1024 * 1024));
    final var upstreams = List.of(this.upstream("", null));

    assertThatThrownBy(() -> this.client.fetchInfo(upstreams, "rack"))
        .isInstanceOf(UpstreamUnavailableException.class)
        .rootCause()
        .hasMessageContaining("more than");
  }

  @Test
  @DisplayName("an upstream URL that is none is a failure")
  void unusableUrl() {
    final var upstreams = List.of(new Upstream("http://a b", false, Duration.ofSeconds(5), null));

    assertThatThrownBy(() -> this.client.fetchInfo(upstreams, "rack"))
        .isInstanceOf(UpstreamUnavailableException.class);
  }

  @Test
  @DisplayName("a gem is fetched from the upstream of its index only, and checked")
  void gemIsChecked() throws IOException {
    this.answer("/a/gems/rack-1.0.gem", 200, "wrong");
    this.answer("/b/gems/rack-1.0.gem", 200, GEM, false);
    final var upstreams = List.of(this.upstream("/a", null), this.upstream("/b", null));

    final var file =
        this.client
            .fetchGem(upstreams, this.gem("/b", "sha256:" + DigestUtils.sha256Hex(GEM)))
            .orElseThrow();

    assertThat(file.checked()).isTrue();
    assertThat(file.length()).isEqualTo(GEM.length);
    assertThat(file.content()).hasBinaryContent(GEM);
    assertThat(this.requests).containsExactly("/b/gems/rack-1.0.gem null");
  }

  @Test
  @DisplayName("a gem that does not match fails, and one without a checksum is not checked")
  void wrongGem() throws IOException {
    this.answer("/gems/rack-1.0.gem", 200, GEM, false);
    final var upstreams = List.of(this.upstream("", null));
    final var wrong = this.gem("", "sha256:" + "0".repeat(64));

    final var content = this.client.fetchGem(upstreams, wrong).orElseThrow().content();

    assertThatThrownBy(content::readAllBytes).isInstanceOf(DigestMismatchException.class);
    assertThat(this.client.fetchGem(upstreams, this.gem("", null)).orElseThrow().checked())
        .isFalse();
    assertThat(this.client.fetchGem(List.of(), this.gem("", null))).isEmpty();
  }

  @Test
  @DisplayName("a gemspec is read to its end")
  void gemspec() throws IOException {
    this.answer("/a/quick/Marshal.4.8/rack-1.0.gemspec.rz", 200, deflate(GEMSPEC), false);
    this.answer("/b/", 404, "");
    final var upstreams = List.of(this.upstream("/a", null), this.upstream("/b", null));

    assertThat(this.client.fetchGemspec(upstreams, this.gem("/a", null)).orElseThrow())
        .isEqualTo(GEMSPEC);
    assertThat(this.client.fetchGemspec(upstreams, this.gem("/b", null))).isEmpty();
  }

  @Test
  @DisplayName("a gemspec that breaks off, is something else or never ends is refused")
  void wrongGemspec() throws IOException {
    final var complete = deflate(GEMSPEC);
    final var endless = new byte[11 * 1024 * 1024];
    System.arraycopy(GEMSPEC, 0, endless, 0, GEMSPEC.length);
    this.answer("/a/", 200, Arrays.copyOf(complete, complete.length - 2), false);
    this.answer("/b/", 200, "<html>");
    this.answer("/c/", 200, deflate("text".getBytes(StandardCharsets.UTF_8)), false);
    this.answer("/d/", 200, deflate(endless), false);

    for (final var path : List.of("/a", "/b", "/c", "/d")) {
      final var upstreams = List.of(this.upstream(path, null));
      final var gem = this.gem(path, null);

      assertThatThrownBy(() -> this.client.fetchGemspec(upstreams, gem))
          .as(path)
          .isInstanceOf(UpstreamUnavailableException.class);
    }
  }

  @Test
  @DisplayName("the versions are handed over while they arrive")
  void versions() throws IOException {
    this.answer("/a/versions", 200, VERSIONS);
    this.answer("/b/", 404, "");

    assertThat(this.client.fetchVersions(this.upstream("/a", null)).orElseThrow())
        .hasContent(VERSIONS);
    assertThat(this.client.fetchVersions(this.upstream("/b", null))).isEmpty();
  }

  private static ByteArrayResource copyOf(final String content) {
    return new ByteArrayResource(content.getBytes(StandardCharsets.UTF_8));
  }

  @Test
  @DisplayName("a copy of the versions is brought up to date with the end of the file")
  void updatedVersions() throws IOException {
    final var now = VERSIONS + "rack 1.0,2.0 bb\n";
    this.answerRanges(now, Base64.getEncoder().encodeToString(DigestUtils.sha256(now)));

    try (var updated =
        this.client.fetchUpdatedVersions(this.upstream("", null), copyOf(VERSIONS)).orElseThrow()) {
      assertThat(updated.openInputStream()).hasContent(now);
    }
  }

  @Test
  @DisplayName("a file that was written anew, or has no digest, is not appended to the copy")
  void rewrittenVersions() throws IOException {
    final var rewritten = VERSIONS.replace("rack", "rake") + "rack 2.0 bb\n";
    this.answerRanges(rewritten, Base64.getEncoder().encodeToString(DigestUtils.sha256(rewritten)));
    final var upstream = this.upstream("", null);

    assertThat(this.client.fetchUpdatedVersions(upstream, copyOf(VERSIONS))).isEmpty();
    assertThat(this.client.fetchUpdatedVersions(upstream, copyOf(""))).isEmpty();

    this.server.removeContext("/versions");
    this.answerRanges(VERSIONS, null);
    assertThat(this.client.fetchUpdatedVersions(upstream, copyOf(VERSIONS))).isEmpty();
  }

  @Test
  @DisplayName("an upstream that knows no ranges, or no such range, leaves the copy as it is")
  void noRanges() throws IOException {
    this.answer("/a/versions", 200, VERSIONS);
    this.answer("/b/versions", 416, "");

    assertThat(this.client.fetchUpdatedVersions(this.upstream("/a", null), copyOf(VERSIONS)))
        .isEmpty();
    assertThat(this.client.fetchUpdatedVersions(this.upstream("/b", null), copyOf(VERSIONS)))
        .isEmpty();
  }

  @Test
  @DisplayName("an end that is empty is a failure of the upstream")
  void emptyEnd() {
    this.answerRanges("", "A".repeat(43) + "=");
    final var upstream = this.upstream("", null);
    final var copy = copyOf(VERSIONS);

    assertThatThrownBy(() -> this.client.fetchUpdatedVersions(upstream, copy))
        .isInstanceOf(IOException.class);
  }
}
