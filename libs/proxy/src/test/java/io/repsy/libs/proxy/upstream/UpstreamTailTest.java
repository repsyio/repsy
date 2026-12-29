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
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

@DisplayName("The end of a file of an upstream")
class UpstreamTailTest {

  private static final String HOST = "127.0.0.1";
  private static final String SHA256 = "oQBz78Cj1q3qlg1ijs/m5/3A5CNkDtzQpIoPavqpq1s=";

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

  /** Answers the requested range as the body, so a test sees what was asked for. */
  private Optional<UpstreamTail> fetch(final int status, final Map<String, String> headers)
      throws IOException {

    this.server.createContext(
        "/file",
        exchange -> {
          final var body =
              exchange.getRequestHeaders().getFirst("Range").getBytes(StandardCharsets.UTF_8);
          headers.forEach(exchange.getResponseHeaders()::add);
          exchange.sendResponseHeaders(status, body.length);
          exchange.getResponseBody().write(body);
          exchange.close();
        });
    final var url = "http://" + HOST + ":" + this.server.getAddress().getPort();

    return this.client.fetchTail(
        new Upstream(url, false, Duration.ofSeconds(5), null), URI.create(url + "/file"), 7);
  }

  @ParameterizedTest(name = "{0}")
  @ValueSource(strings = {"sha-256=:%s:", "sha-256=\"%s\"", "md5=:abc=:, SHA-256=%s"})
  @DisplayName("is asked for from its first byte, with the digest of the whole file")
  void partial(final String digest) throws IOException {
    final var tail = this.fetch(206, Map.of("Repr-Digest", digest.formatted(SHA256))).orElseThrow();

    assertThat(tail.partial()).isTrue();
    assertThat(tail.sha256()).isEqualTo(SHA256);
    assertThat(tail.file().content()).hasContent("bytes=7-");
  }

  @Test
  @DisplayName("may be the whole file, and its digest may have the older name or be missing")
  void whole() throws IOException {
    final var tail = this.fetch(200, Map.of("Digest", "sha-256=" + SHA256)).orElseThrow();

    assertThat(tail.partial()).isFalse();
    assertThat(tail.sha256()).isEqualTo(SHA256);
  }

  @Test
  @DisplayName("has no digest when the upstream names none that is known")
  void withoutDigest() throws IOException {
    assertThat(this.fetch(206, Map.of("Digest", "md5=abc=")).orElseThrow().sha256()).isNull();
  }

  @ParameterizedTest(name = "{0}")
  @ValueSource(ints = {404, 416})
  @DisplayName("is empty when the upstream has no such part")
  void absent(final int status) throws IOException {
    assertThat(this.fetch(status, Map.of())).isEmpty();
  }

  @Test
  @DisplayName("fails when the upstream is down")
  void down() {
    assertThatThrownBy(() -> this.fetch(503, Map.of())).isInstanceOf(IOException.class);
  }
}
