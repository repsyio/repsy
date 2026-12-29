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
package io.repsy.protocols.helm.shared.proxy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.groups.Tuple.tuple;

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
import java.util.ArrayList;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.zip.GZIPOutputStream;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.yaml.snakeyaml.Yaml;

@DisplayName("Reading a classic Helm repository upstream")
class HelmUpstreamClientTest {

  private static final String HOST = "127.0.0.1";
  private static final String HASH = "a".repeat(64);
  private static final byte[] CONTENT = "chart".getBytes(StandardCharsets.UTF_8);

  /** Every request: its path, and its credentials. */
  private final List<String> requests = new CopyOnWriteArrayList<>();

  private final HelmUpstreamClient client =
      new HelmUpstreamClient(
          new UpstreamClient(
              new GuardedHttpClientProvider(new OutboundUrlValidator(List.of(HOST, "localhost")))));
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

  private void answer(final String path, final byte[] body, final @Nullable String encoding) {
    this.server.createContext(
        path,
        exchange -> {
          this.requests.add(path + " " + exchange.getRequestHeaders().getFirst("Authorization"));
          if (encoding != null) {
            exchange.getResponseHeaders().add("Content-Encoding", encoding);
          }
          exchange.sendResponseHeaders(200, body.length);
          exchange.getResponseBody().write(body);
          exchange.close();
        });
  }

  private void answerIndex(final String yaml) {
    this.answer("/charts/index.yaml", yaml.getBytes(StandardCharsets.UTF_8), null);
  }

  private String url(final String host, final String path) {
    return "http://" + host + ":" + this.server.getAddress().getPort() + path;
  }

  private Upstream upstream() {
    return new Upstream(
        this.url(HOST, "/charts/"),
        false,
        Duration.ofSeconds(5),
        new Upstream.Credentials("user", "secret"));
  }

  private List<HelmUpstreamChart> read(final Set<String> taken) throws IOException {

    final var charts = new ArrayList<HelmUpstreamChart>();

    try (var file = this.client.fetchIndex(this.upstream());
        var index = new HelmUpstreamIndex(file.openInputStream(), taken)) {
      for (var chart = index.next(); chart.isPresent(); chart = index.next()) {
        charts.add(chart.get());
      }
    }

    return charts;
  }

  private List<HelmUpstreamChart> read(final String yaml) throws IOException {
    this.answerIndex(yaml);
    return this.read(new HashSet<>());
  }

  private static Map<String, Object> entryOf(final HelmUpstreamChart chart) {
    return new Yaml().load(chart.entry());
  }

  private static String digestOf(final byte[] content) throws Exception {
    return "sha256:"
        + HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content));
  }

  private HelmUpstreamChart chart(final String host, final @Nullable String digest) {
    return new HelmUpstreamChart("web", "1.0.0", digest, this.url(host, "/files/web.tgz"), "{}");
  }

  @Test
  @DisplayName("every version has its link, digest and address, relative or on another host")
  void addresses() throws IOException {
    final var charts =
        this.read(
            """
            apiVersion: v1
            entries:
              web-app:
              - version: 1.0.0-rc-1
                digest: %s
                urls:
                - files/web.tgz
              - version: v0.9.0
                digest: sha256:%s
                urls: ["oci://host/web", "https://files.example/web.tgz"]
            """
                .formatted(HASH.toUpperCase(), HASH));

    assertThat(charts)
        .extracting(HelmUpstreamChart::filename, HelmUpstreamChart::digest, HelmUpstreamChart::url)
        .containsExactly(
            tuple(
                "web-app-1.0.0-rc-1.tgz",
                "sha256:" + HASH,
                this.url(HOST, "/charts/files/web.tgz")),
            tuple("web-app-v0.9.0.tgz", "sha256:" + HASH, "https://files.example/web.tgz"));
    assertThat(entryOf(charts.getFirst()))
        .containsEntry("urls", List.of("charts/web-app-1.0.0-rc-1.tgz"));
  }

  @Test
  @DisplayName("the other fields of an entry stay as they are, in one line")
  void fieldsAreKept() throws IOException {
    final var fields =
        """
        annotations:
          images: |
            - name: web
              image: "x"
          "odd: key": 'it''s'
        appVersion: "1.10"
        kubeVersion: '>=1.25'
        created: 2026-01-02T03:04:05.678Z
        deprecated: true
        description: "tab\\t, line\\n and \\u00e9 \\U0001F600"
        dependencies:
        - {name: db, version: 1.x.x, condition: db.enabled}
        digest: %s
        home:
        keywords: [a, "no", "12"]
        size: 12
        name: web
        version: 1.0.0
        """
            .formatted(HASH);
    final var charts =
        this.read(
            "apiVersion: v1\nentries:\n  web:\n  -\n"
                + fields.indent(4)
                + "    urls:\n    - a.tgz\n");

    final var entry = entryOf(charts.getFirst());

    assertThat(entry.remove("urls")).isEqualTo(List.of("charts/web-1.0.0.tgz"));
    assertThat(entry).isEqualTo(normalized(new Yaml().load(fields)));
    assertThat(charts.getFirst().entry()).doesNotContain("\n");
  }

  /** The time without quotes is text for Helm; only SnakeYAML makes a date of it. */
  private static Map<String, Object> normalized(final Map<String, Object> fields) {
    fields.put("created", "2026-01-02T03:04:05.678Z");
    return fields;
  }

  @Test
  @DisplayName("a version without an address that can be read stays listed")
  void versionsWithoutAddress() throws IOException {
    final var charts =
        this.read(
            """
            apiVersion: v1
            entries:
              web:
              - {version: 1.0.0, urls: ["oci://host/web:1.0.0"]}
              - {version: 1.0.1, urls: ["not an address"], digest: md5}
              - {version: 1.0.2}
              - {version: 1.0.3, urls: []}
            """);

    assertThat(charts)
        .extracting(HelmUpstreamChart::version)
        .containsExactly("1.0.0", "1.0.1", "1.0.2", "1.0.3");
    assertThat(charts)
        .allSatisfy(
            chart -> {
              assertThat(chart.url()).isNull();
              assertThat(chart.digest()).isNull();
              assertThat(entryOf(chart)).containsKey("urls");
            });
    assertThat(this.client.fetchChart(this.upstream(), charts.getFirst())).isEmpty();
  }

  @Test
  @DisplayName("what cannot be a link is left out, and its name still belongs to the upstream")
  void oddEntries() throws IOException {
    final var taken = new HashSet<>(Set.of("own"));
    this.answerIndex(
        """
        apiVersion: v1
        generated: {a: [b]}
        entries:
          own: [{version: 1.0.0, urls: [own.tgz]}]
          "../up": [{version: 1.0.0, urls: [up.tgz]}]
          web: [{version: "1/0", urls: [web.tgz]}, {urls: [web.tgz]}, text]
          none:
          app: [{version: 2.0.0, urls: [app.tgz]}]
          app: [{version: 3.0.0, urls: [app.tgz]}]
        """);

    assertThat(this.read(taken))
        .extracting(HelmUpstreamChart::filename)
        .containsExactly("app-2.0.0.tgz");
    assertThat(taken).containsExactlyInAnyOrder("own", "web", "app");
  }

  @Test
  @DisplayName("a compressed index is read")
  void gzip() throws IOException {
    final var body = new ByteArrayOutputStream();
    try (var gzip = new GZIPOutputStream(body)) {
      gzip.write("apiVersion: v1\nentries: {}\n".getBytes(StandardCharsets.UTF_8));
    }
    this.answer("/charts/index.yaml", body.toByteArray(), "gzip");

    assertThat(this.read(new HashSet<>())).isEmpty();
  }

  @ParameterizedTest(name = "{0}")
  @ValueSource(
      strings = {
        "",
        "<html><body>Sign in</body></html>",
        "[]",
        "entries: {}",
        "apiVersion: v1\nentries: {web: [{version: 1.0.0",
        "apiVersion: v1\nx: &x [a]\nentries: {web: [{version: 1.0.0, y: *x}]}",
        "apiVersion: v1\n? [a]\n: b\n",
      })
  @DisplayName("something else than an index is an upstream that cannot answer")
  void unreadable(final String body) {
    this.answerIndex(body);
    final var upstream = this.upstream();

    assertThatThrownBy(() -> this.client.fetchIndex(upstream))
        .isInstanceOf(UpstreamUnavailableException.class);
  }

  @Test
  @DisplayName("an entry that is nested too deeply is refused")
  void tooDeep() {
    this.answerIndex(
        "{apiVersion: v1, entries: {web: [{version: 1.0.0, x: %s%s}]}}"
            .formatted("[".repeat(60), "]".repeat(60)));
    final var upstream = this.upstream();

    assertThatThrownBy(() -> this.client.fetchIndex(upstream))
        .hasRootCauseMessage("The index of the upstream has an entry that is too large");
  }

  @Test
  @DisplayName("an upstream without an index cannot answer; it is not one without charts")
  void noIndex() {
    final var upstream = this.upstream();

    assertThatThrownBy(() -> this.client.fetchIndex(upstream))
        .isInstanceOf(UpstreamUnavailableException.class);
  }

  @Test
  @DisplayName("a chart is checked, and the credentials go to the origin of the upstream only")
  void fetchesCharts() throws Exception {
    this.answer("/files/web.tgz", CONTENT, null);
    final var digest = digestOf(CONTENT);

    for (final var host : List.of(HOST, "localhost")) {
      final var file =
          this.client.fetchChart(this.upstream(), this.chart(host, digest)).orElseThrow();
      try (var content = file.content()) {
        assertThat(content.readAllBytes()).isEqualTo(CONTENT);
      }
    }

    assertThat(this.requests)
        .containsExactly("/files/web.tgz Basic dXNlcjpzZWNyZXQ=", "/files/web.tgz null");
  }

  @Test
  @DisplayName("a chart that does not match its digest fails before its end")
  void wrongChart() throws IOException {
    this.answer("/files/web.tgz", CONTENT, null);

    final var file =
        this.client.fetchChart(this.upstream(), this.chart(HOST, "sha256:" + HASH)).orElseThrow();

    try (var content = file.content()) {
      assertThatThrownBy(content::readAllBytes).isInstanceOf(DigestMismatchException.class);
    }
  }

  @Test
  @DisplayName("a chart without a digest is not checked, one that is gone is empty")
  void uncheckedAndGone() throws IOException {
    this.answer("/files/web.tgz", CONTENT, null);

    final var file = this.client.fetchChart(this.upstream(), this.chart(HOST, null)).orElseThrow();
    try (var content = file.content()) {
      assertThat(content.readAllBytes()).isEqualTo(CONTENT);
    }

    final var gone = new HelmUpstreamChart("web", "1.0.0", null, this.url(HOST, "/gone.tgz"), "{}");
    assertThat(this.client.fetchChart(this.upstream(), gone)).isEmpty();
  }

  @Test
  @DisplayName("an upstream that is down cannot answer")
  void down() {
    this.server.stop(0);
    final var upstream = this.upstream();
    final var chart = this.chart(HOST, null);

    assertThatThrownBy(() -> this.client.fetchChart(upstream, chart))
        .isInstanceOf(UpstreamUnavailableException.class);
  }
}
