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
package io.repsy.protocols.golang.shared.proxy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sun.net.httpserver.HttpServer;
import io.repsy.libs.proxy.http.GuardedHttpClientProvider;
import io.repsy.libs.proxy.http.OutboundUrlValidator;
import io.repsy.libs.proxy.upstream.Upstream;
import io.repsy.libs.proxy.upstream.UpstreamClient;
import io.repsy.libs.proxy.upstream.UpstreamUnavailableException;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

@DisplayName("Reading a module from the upstream Go module proxies")
class GoUpstreamClientTest {

  private static final String HOST = "127.0.0.1";
  private static final String BASE = "/github.com/!burnt!sushi/toml/@v/";
  private static final GoProxyPath LIST = path(BASE + "list");
  private static final GoProxyPath ZIP = path(BASE + "v2.0.0+incompatible.zip");
  private static final int TOO_LARGE = 16 * 1024 * 1024 + 1;

  private final List<String> requests = new CopyOnWriteArrayList<>();
  private final GoUpstreamClient client =
      new GoUpstreamClient(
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

  private static GoProxyPath path(final String path) {
    return GoProxyPath.parse(path).orElseThrow();
  }

  private void answer(final String name, final int status, final String body, final long length) {
    this.server.createContext(
        "/" + name,
        exchange -> {
          this.requests.add(exchange.getRequestURI().getRawPath());
          exchange.sendResponseHeaders(status, length);
          exchange.getResponseBody().write(body.getBytes(StandardCharsets.UTF_8));
          exchange.close();
        });
  }

  private void answer(final String name, final int status, final String body) {
    this.answer(name, status, body, body.isEmpty() ? -1 : body.length());
  }

  private List<Upstream> upstreams(final String... names) {
    return Arrays.stream(names)
        .map(
            name ->
                new Upstream(
                    "http://" + HOST + ":" + this.server.getAddress().getPort() + "/" + name,
                    false,
                    Duration.ofSeconds(5),
                    null))
        .toList();
  }

  @ParameterizedTest
  @ValueSource(ints = {404, 410})
  @DisplayName("the next upstream is asked for what the first one does not have")
  void nextUpstream(final int status) throws IOException {
    this.answer("a", status, "not found");
    this.answer("b", 200, "v1.0.0\n");

    final var list = this.client.fetchText(this.upstreams("a", "b"), LIST).orElseThrow();

    assertThat(list).asString(StandardCharsets.UTF_8).isEqualTo("v1.0.0\n");
    assertThat(this.requests).containsExactly("/a" + LIST.path(), "/b" + LIST.path());
  }

  @Test
  @DisplayName("an empty version list is an answer: the module has no tagged version")
  void emptyList() throws IOException {
    this.answer("a", 200, "");

    assertThat(this.client.fetchText(this.upstreams("a"), LIST)).hasValue(new byte[0]);
  }

  @Test
  @DisplayName("a zip is asked for as the protocol names it")
  void zip() throws IOException {
    this.answer("a", 200, "PK-zip");

    try (var zip = this.client.fetchZip(this.upstreams("a"), ZIP).orElseThrow()) {
      assertThat(zip.length()).isEqualTo(6);
      assertThat(zip.readAllBytes()).asString(StandardCharsets.UTF_8).isEqualTo("PK-zip");
    }
    assertThat(this.requests).containsExactly("/a" + ZIP.path());
  }

  @Test
  @DisplayName("what no upstream has is empty")
  void missing() throws IOException {
    this.answer("a", 404, "");
    final var upstreams = this.upstreams("a");

    assertThat(this.client.fetchText(upstreams, LIST)).isEmpty();
    assertThat(this.client.fetchZip(upstreams, ZIP)).isEmpty();
  }

  @Test
  @DisplayName("a page and a failure are no answer")
  void pageAndFailure() {
    this.answer("page", 200, "<html>Sign in</html>");
    this.answer("down", 503, "");

    for (final var upstreams : List.of(this.upstreams("page"), this.upstreams("down"))) {
      assertThatThrownBy(() -> this.client.fetchText(upstreams, LIST))
          .isInstanceOf(UpstreamUnavailableException.class);
      assertThatThrownBy(() -> this.client.fetchZip(upstreams, ZIP))
          .isInstanceOf(UpstreamUnavailableException.class);
    }
  }

  @Test
  @DisplayName("a text file that breaks off or is too large is no answer")
  void unusableText() {
    this.answer("short", 200, "v1.0.0\n", 20);
    this.answer("large", 200, "v".repeat(TOO_LARGE));

    for (final var upstreams : List.of(this.upstreams("short"), this.upstreams("large"))) {
      assertThatThrownBy(() -> this.client.fetchText(upstreams, LIST))
          .isInstanceOf(UpstreamUnavailableException.class);
    }
  }

  @Test
  @DisplayName("an unusable URL is an upstream that cannot answer")
  void unusableUrl() {
    final var upstreams = List.of(new Upstream("http://[", false, Duration.ofSeconds(1), null));

    assertThatThrownBy(() -> this.client.fetchText(upstreams, LIST))
        .isInstanceOf(UpstreamUnavailableException.class);
  }
}
