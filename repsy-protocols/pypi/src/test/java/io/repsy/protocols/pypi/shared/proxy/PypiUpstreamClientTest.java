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
package io.repsy.protocols.pypi.shared.proxy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sun.net.httpserver.HttpServer;
import io.repsy.libs.proxy.http.GuardedHttpClientProvider;
import io.repsy.libs.proxy.http.OutboundUrlValidator;
import io.repsy.libs.proxy.upstream.DigestMismatchException;
import io.repsy.libs.proxy.upstream.Upstream;
import io.repsy.libs.proxy.upstream.UpstreamClient;
import io.repsy.libs.proxy.upstream.UpstreamUnavailableException;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.HexFormat;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.ObjectMapper;

@DisplayName("Reading a project from the upstream package indexes")
class PypiUpstreamClientTest {

  private static final String HOST = "127.0.0.1";
  private static final String WHEEL = "demo-1.0-py3-none-any.whl";
  private static final String HASH = "a".repeat(64);
  private static final byte[] CONTENT = "wheel".getBytes(StandardCharsets.UTF_8);

  /** Every request: its path as it was sent, and its credentials. */
  private final List<String> requests = new CopyOnWriteArrayList<>();

  private final PypiUpstreamClient client =
      new PypiUpstreamClient(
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

  private void answer(final String path, final int status, final String body) {
    this.server.createContext(
        path,
        exchange -> {
          final var exact = exchange.getRequestURI().getPath().equals(path);
          final var bytes = exact ? body.getBytes(StandardCharsets.UTF_8) : new byte[0];
          this.requests.add(
              exchange.getRequestURI().getRawPath()
                  + " "
                  + exchange.getRequestHeaders().getFirst("Authorization"));
          exchange.sendResponseHeaders(exact ? status : 404, bytes.length == 0 ? -1 : bytes.length);
          exchange.getResponseBody().write(bytes);
          exchange.close();
        });
  }

  private String url(final String host, final String path) {
    return "http://" + host + ":" + this.server.getAddress().getPort() + path;
  }

  private Upstream upstream(final String path) {
    return this.upstream(path, null);
  }

  private Upstream upstream(final String path, final Upstream.@Nullable Credentials credentials) {
    return new Upstream(this.url(HOST, path), false, Duration.ofSeconds(5), credentials);
  }

  private List<PypiIndexFile> index(final String upstreamPath) throws IOException {
    return this.client.fetchIndex(List.of(this.upstream(upstreamPath)), "demo").orElseThrow();
  }

  private PypiIndexFile file(final String host, final @Nullable String digest) {
    return new PypiIndexFile(
        WHEEL, this.url(host, "/files/" + WHEEL), digest, null, null, null, null);
  }

  private static String digest() throws Exception {
    return "sha256:"
        + HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(CONTENT));
  }

  @Test
  @DisplayName("a JSON index gives the hash, the size, the Python versions and the metadata")
  void jsonIndex() throws IOException {
    this.answer(
        "/simple/demo/",
        200,
        """
        {"meta":{"api-version":"1.4"},"files":[
          {"filename":"%s","url":"../../files/%s","hashes":{"md5":"%s","sha256":"%s"},
            "requires-python":">=3.9","size":5,"yanked":"broken",
            "core-metadata":{"sha256":"%s"}},
          {"filename":"demo-1.0.tar.gz","url":"https://files.example/demo-1.0.tar.gz",
            "hashes":{},"yanked":true,"core-metadata":false,"data-dist-info-metadata":true},
          {"filename":"demo-0.9.zip","url":"https://files.example/demo-0.9.zip","yanked":false,
            "dist-info-metadata":true},
          {"filename":"../demo-0.8.zip","url":"https://files.example/demo-0.8.zip"},
          {"filename":"demo-0.7.zip","url":"file:///etc/demo-0.7.zip"},
          {"filename":"demo-0.6.zip","url":"https://files example/"},
          {"url":"https://files.example/demo-0.5.zip"}, "text"]}
        """
            .formatted(WHEEL, WHEEL, "b".repeat(32), HASH, HASH));

    assertThat(this.index(""))
        .containsExactly(
            new PypiIndexFile(
                WHEEL,
                this.url(HOST, "/files/" + WHEEL),
                "sha256:" + HASH,
                ">=3.9",
                "broken",
                "sha256:" + HASH,
                5L),
            new PypiIndexFile(
                "demo-1.0.tar.gz",
                "https://files.example/demo-1.0.tar.gz",
                null,
                null,
                "",
                null,
                null),
            new PypiIndexFile(
                "demo-0.9.zip", "https://files.example/demo-0.9.zip", null, null, null, "", null));
  }

  @Test
  @DisplayName("an HTML index gives the same, its links resolved and its attributes unescaped")
  void htmlIndex() throws IOException {
    this.answer(
        "/simple/demo/",
        200,
        """
        <!DOCTYPE html><html><body><a href="/">Home</a><a>none</a>
        <a href="../../files/%s#sha256=%s" data-requires-python="&gt;=3.9" data-yanked
            data-core-metadata="sha256=%s">%s</a>
        <a href="demo-1.0%%2Bcpu.tar.gz" data-requires-python='>=3.8'
            data-dist-info-metadata="true">x</a>
        <a href="demo-0.9.zip#md5=short" data-core-metadata="false">x</a>
        <a href="mailto:demo.zip">x</a></body></html>
        """
            .formatted(WHEEL, HASH, HASH, WHEEL));

    assertThat(this.index("/simple/"))
        .containsExactly(
            new PypiIndexFile(
                WHEEL,
                this.url(HOST, "/files/" + WHEEL),
                "sha256:" + HASH,
                ">=3.9",
                "",
                "sha256:" + HASH,
                null),
            new PypiIndexFile(
                "demo-1.0+cpu.tar.gz",
                this.url(HOST, "/simple/demo/demo-1.0%2Bcpu.tar.gz"),
                null,
                ">=3.8",
                null,
                "",
                null),
            new PypiIndexFile(
                "demo-0.9.zip",
                this.url(HOST, "/simple/demo/demo-0.9.zip"),
                null,
                null,
                null,
                null,
                null));
  }

  @Test
  @DisplayName("an index that is not below /simple is found, too")
  void indexBelowAnotherPath() throws IOException {
    this.answer("/whl/cpu/demo/", 200, "<a href='demo-1.0.zip'>x</a>");
    this.answer("/", 404, "");

    assertThat(this.index("/whl/cpu/")).hasSize(1);
    assertThat(this.requests).containsExactly("/whl/cpu/simple/demo/ null", "/whl/cpu/demo/ null");
  }

  @Test
  @DisplayName("an upstream without files of the project is passed over")
  void emptyIndex() throws IOException {
    this.answer("/a/simple/demo/", 200, "{\"name\":\"demo\"}");
    this.answer("/b/simple/demo/", 200, "<html>Sign in</html>");
    this.answer("/c/simple/demo/", 200, "<a href='demo-1.0.zip'>x</a>");
    final var empty = List.of(this.upstream("/a"), this.upstream("/b"));
    final var all = List.of(this.upstream("/a"), this.upstream("/b"), this.upstream("/c"));

    assertThat(this.client.fetchIndex(empty, "demo")).isEmpty();
    assertThat(this.client.fetchIndex(all, "demo")).isPresent();
  }

  @ParameterizedTest
  @ValueSource(ints = {200, 503})
  @DisplayName("an answer that cannot be read is a failure, not a missing project")
  void unusableAnswer(final int status) {
    this.answer("/simple/demo/", status, "{ no json");
    final var upstreams = List.of(this.upstream(""));

    assertThatThrownBy(() -> this.client.fetchIndex(upstreams, "demo"))
        .isInstanceOf(UpstreamUnavailableException.class);
  }

  @Test
  @DisplayName("a file is found by its name, and so is the metadata file it announces")
  void findFile() {
    final var wheel =
        new PypiIndexFile(WHEEL, "https://f/" + WHEEL, null, null, null, "sha256:" + HASH, 5L);
    final var sdist = new PypiIndexFile("demo.zip", "https://f/demo.zip", null, null, null, "", 5L);
    final var plain = new PypiIndexFile("old.zip", "https://f/old.zip", null, null, null, null, 5L);
    final var index = List.of(wheel, sdist, plain);

    assertThat(PypiUpstreamClient.findFile(index, WHEEL)).contains(wheel);
    assertThat(PypiUpstreamClient.findFile(index, WHEEL + ".metadata"))
        .contains(
            new PypiIndexFile(
                WHEEL + ".metadata",
                "https://f/" + WHEEL + ".metadata",
                "sha256:" + HASH,
                null,
                null,
                null,
                null));
    assertThat(PypiUpstreamClient.findFile(index, "demo.zip.metadata").orElseThrow().digest())
        .isNull();
    assertThat(PypiUpstreamClient.findFile(index, "old.zip.metadata")).isEmpty();
  }

  @Test
  @DisplayName("the credentials of an upstream are sent to its own origin only")
  void credentials() throws Exception {
    this.answer("/files/" + WHEEL, 200, "wheel");
    final var upstreams =
        List.of(this.upstream("/simple", new Upstream.Credentials("robot", "test-only")));

    for (final var host : List.of(HOST, "localhost")) {
      final var found = this.client.fetchFile(upstreams, this.file(host, digest())).orElseThrow();

      assertThat(found.checked()).isTrue();
      assertThat(found.length()).isEqualTo(CONTENT.length);
      assertThat(found.content().readAllBytes()).isEqualTo(CONTENT);
    }

    assertThat(this.requests.getFirst()).contains(" Basic ");
    assertThat(this.requests.getLast()).endsWith(" null");
  }

  @Test
  @DisplayName("a file that does not match its hash fails, one without a hash is not checked")
  void hashes() throws Exception {
    this.answer("/files/" + WHEEL, 200, "wheel");
    final var upstreams = List.of(this.upstream(""));

    final var wrong =
        this.client.fetchFile(upstreams, this.file(HOST, "sha256:" + HASH)).orElseThrow();
    final var unchecked = this.client.fetchFile(upstreams, this.file(HOST, null)).orElseThrow();

    try (var content = wrong.content()) {
      assertThatThrownBy(content::readAllBytes).isInstanceOf(DigestMismatchException.class);
    }
    assertThat(unchecked.checked()).isFalse();
    assertThat(unchecked.content().readAllBytes()).isEqualTo(CONTENT);
  }

  @Test
  @DisplayName("a file that is gone is missing, and one that cannot be asked for is a failure")
  void missingFile() throws Exception {
    final var upstreams = List.of(this.upstream(""));
    final var gone = this.file(HOST, null);
    this.answer("/", 404, "");

    assertThat(this.client.fetchFile(List.of(), gone)).isEmpty();
    assertThat(this.client.fetchFile(upstreams, gone)).isEmpty();

    this.server.stop(0);
    assertThatThrownBy(() -> this.client.fetchFile(upstreams, gone))
        .isInstanceOf(UpstreamUnavailableException.class);
  }

  @Test
  @DisplayName("the page of a project links to this repository and escapes what the upstream wrote")
  void page() {
    final var html =
        new String(
            PypiIndexPage.render(
                "demo",
                "https://repsy.example/pypi",
                List.of(
                    new PypiIndexFile(
                        WHEEL, "https://f/x", "sha256:" + HASH, ">=3.9", "\"<b>", "sha256:cd", 5L),
                    new PypiIndexFile("demo.zip", "https://f/y", null, null, null, "", null),
                    new PypiIndexFile("old.zip", "https://f/z", null, null, null, null, null))),
            StandardCharsets.UTF_8);

    assertThat(html)
        .contains(
            "<a href=\"https://repsy.example/pypi/demo/-/"
                + WHEEL
                + "#sha256="
                + HASH
                + "\" data-requires-python=\"&gt;=3.9\" data-yanked=\"&quot;&lt;b&gt;\""
                + " data-dist-info-metadata=\"sha256=cd\" data-core-metadata=\"sha256=cd\">"
                + WHEEL
                + "</a>")
        .contains("/-/demo.zip\" data-dist-info-metadata=\"true\" data-core-metadata=\"true\">")
        .contains("<a href=\"https://repsy.example/pypi/demo/-/old.zip\">old.zip</a>")
        .doesNotContain("https://f/");
  }

  @ParameterizedTest
  @ValueSource(strings = {"{\"files\":[]", "<html>"})
  @DisplayName("an index above the limit is an upstream that cannot answer, JSON or HTML")
  void oversizedIndex(final String start) {
    this.answer("/simple/demo/", 200, start + " ".repeat(33 * 1024 * 1024) + "}");

    assertThatThrownBy(() -> this.index("/simple"))
        .isInstanceOf(UpstreamUnavailableException.class)
        .rootCause()
        .hasMessageContaining("more than");
  }
}
