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
package io.repsy.libs.proxy.upstream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sun.net.httpserver.HttpServer;
import io.repsy.libs.proxy.http.GuardedHttpClientProvider;
import io.repsy.libs.proxy.http.OutboundUrlValidator;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

@DisplayName("Reading a file from the upstreams of a proxy repository")
class UpstreamClientTest {

  private static final String HOST = "127.0.0.1";
  private static final String FILE = "org/example/lib.jar";
  private static final Duration TIMEOUT = Duration.ofSeconds(5);

  private final List<String> authorizations = new CopyOnWriteArrayList<>();
  private final UpstreamClient client =
      new UpstreamClient(new GuardedHttpClientProvider(new OutboundUrlValidator(List.of(HOST))));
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

  private Upstream upstream(final String base) {
    return new Upstream(this.url(base), false, TIMEOUT, null);
  }

  private String url(final String base) {
    return "http://" + HOST + ":" + this.server.getAddress().getPort() + base;
  }

  private void answer(final String path, final int status, final String body) {
    this.server.createContext(
        path,
        exchange -> {
          this.authorizations.add(
              String.valueOf(exchange.getRequestHeaders().getFirst("Authorization")));
          final var bytes = body.getBytes(StandardCharsets.UTF_8);
          exchange.sendResponseHeaders(status, bytes.length == 0 ? -1 : bytes.length);
          exchange.getResponseBody().write(bytes);
          exchange.close();
        });
  }

  private static String text(final Optional<InputStream> body) throws IOException {
    try (var in = body.orElseThrow()) {
      return new String(in.readAllBytes(), StandardCharsets.UTF_8);
    }
  }

  @Test
  @DisplayName("the first upstream that has the file answers, in the given order")
  void asksInOrder() throws IOException {
    this.answer("/a/", 404, "");
    this.answer("/b/", 200, "from b");
    this.answer("/c/", 200, "from c");

    final var body =
        this.client.fetch(
            List.of(this.upstream("/a"), this.upstream("/b/"), this.upstream("/c")), FILE);

    assertThat(text(body)).isEqualTo("from b");
    assertThat(this.authorizations).containsExactly("null", "null");
  }

  @ParameterizedTest
  @ValueSource(ints = {401, 403, 404, 410})
  @DisplayName("a client error means that the upstream does not have the file")
  void clientErrorIsNotFound(final int status) throws IOException {
    this.answer("/a/", status, "no");

    assertThat(this.client.fetch(List.of(this.upstream("/a")), FILE)).isEmpty();
  }

  @ParameterizedTest
  @ValueSource(ints = {408, 429, 500, 503})
  @DisplayName("an upstream that cannot answer is a failure, not a missing file")
  void temporaryErrorIsAFailure(final int status) {
    this.answer("/a/", status, "later");
    this.answer("/b/", 404, "");
    final var upstreams = List.of(this.upstream("/a"), this.upstream("/b"));

    assertThatThrownBy(() -> this.client.fetch(upstreams, FILE))
        .isInstanceOf(UpstreamUnavailableException.class);
  }

  @Test
  @DisplayName("a later upstream still answers when an earlier one is down")
  void fallsBackWhenOneIsDown() throws IOException {
    this.answer("/a/", 503, "");
    this.answer("/b/", 200, "from b");

    assertThat(text(this.client.fetch(List.of(this.upstream("/a"), this.upstream("/b")), FILE)))
        .isEqualTo("from b");
  }

  @Test
  @DisplayName("a redirect to a directory listing is not the file")
  void directoryIsNotAFile() throws IOException {
    this.answer("/a/org/example/", 200, "<html>listing</html>");
    this.server.createContext(
        "/a/org/example",
        exchange -> {
          final var slash = exchange.getRequestURI().getPath().endsWith("/");
          exchange.getResponseHeaders().add("Location", "/a/org/example/");
          exchange.sendResponseHeaders(slash ? 200 : 302, -1);
          exchange.close();
        });

    assertThat(this.client.fetch(List.of(this.upstream("/a")), "org/example")).isEmpty();
  }

  @Test
  @DisplayName("an address that ends with a slash asks for the listing, and names who answered")
  void listingIsAnswered() throws IOException {
    this.answer("/a/org/example/", 200, "<html>listing</html>");
    final var uri = URI.create(this.url("/a/org/example/"));

    final var listing = this.client.fetch(this.upstream("/a"), uri, Map.of()).orElseThrow();

    assertThat(listing.uri()).isEqualTo(uri);
    assertThat(text(Optional.of(listing.content()))).isEqualTo("<html>listing</html>");
  }

  @Test
  @DisplayName("the credentials are sent as HTTP Basic and never printed")
  void sendsCredentials() throws IOException {
    this.answer("/a/", 200, "private");
    final var credentials = new Upstream.Credentials("reader", "s3cret");
    final var upstream = new Upstream(this.url("/a"), false, TIMEOUT, credentials);

    assertThat(text(this.client.fetch(List.of(upstream), FILE))).isEqualTo("private");
    assertThat(this.authorizations)
        .containsExactly(
            "Basic "
                + Base64.getEncoder()
                    .encodeToString("reader:s3cret".getBytes(StandardCharsets.UTF_8)));
    assertThat(upstream.toString()).contains("reader").doesNotContain("s3cret");
  }

  @Test
  @DisplayName("an address that is not allowed is not called")
  void refusesAPrivateAddress() {
    final var guarded =
        new UpstreamClient(new GuardedHttpClientProvider(new OutboundUrlValidator(List.of())));
    this.answer("/a/", 200, "internal");
    final var upstreams = List.of(this.upstream("/a"));

    assertThatThrownBy(() -> guarded.fetch(upstreams, FILE))
        .isInstanceOf(UpstreamUnavailableException.class);
    assertThat(this.authorizations).isEmpty();
  }

  @Test
  @DisplayName("the path is encoded, the base URL is taken as it is")
  void encodesThePath() {
    assertThat(UpstreamClient.uriOf("https://host/maven2/", "/a/b+c%d.jar"))
        .hasToString("https://host/maven2/a/b+c%25d.jar");
  }
}
