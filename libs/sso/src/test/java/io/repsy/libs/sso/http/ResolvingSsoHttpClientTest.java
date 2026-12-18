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
package io.repsy.libs.sso.http;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sun.net.httpserver.HttpServer;
import io.repsy.libs.sso.SsoFailure;
import io.repsy.libs.sso.SsoProtocolException;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.apache.hc.client5.http.DnsResolver;
import org.apache.hc.client5.http.SystemDefaultDnsResolver;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** The HTTP client the protocol code reaches the IdPs with. */
class ResolvingSsoHttpClientTest {

  private static HttpServer server;
  private static ResolvingSsoHttpClient http;

  @BeforeAll
  static void start() throws IOException {
    server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.createContext(
        "/ok",
        exchange -> {
          final var body =
              (exchange.getRequestMethod()
                      + " "
                      + exchange.getRequestHeaders().getFirst("Accept")
                      + " "
                      + exchange.getRequestHeaders().getFirst("X-Test")
                      + " "
                      + new String(
                          exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8))
                  .getBytes(StandardCharsets.UTF_8);
          exchange.getResponseHeaders().add("Content-Type", "text/plain");
          exchange.sendResponseHeaders(200, body.length);
          try (var out = exchange.getResponseBody()) {
            out.write(body);
          }
        });
    server.createContext(
        "/redirect",
        exchange -> {
          exchange.getResponseHeaders().add("Location", "/ok");
          exchange.sendResponseHeaders(302, -1);
          exchange.close();
        });
    server.createContext(
        "/empty",
        exchange -> {
          exchange.sendResponseHeaders(204, -1);
          exchange.close();
        });
    server.start();
    http =
        new ResolvingSsoHttpClient(
            SystemDefaultDnsResolver.INSTANCE, Duration.ofSeconds(5), "Repsy SSO test");
  }

  @AfterAll
  static void stop() throws IOException {
    http.close();
    server.stop(0);
  }

  @Test
  @DisplayName("A GET answers the body of a 200, with the Accept header sent")
  void getsTheBody() throws IOException {
    assertThat(http.get(this.uri("/ok"), "application/json", 1024))
        .isEqualTo("GET application/json null ");
  }

  @Test
  @DisplayName("A GET is refused on another status, a redirect included, and on a large body")
  void getRefusesOtherAnswers() {
    assertThatThrownBy(() -> http.get(this.uri("/redirect"), "*/*", 1024))
        .isInstanceOf(IOException.class)
        .hasMessage("the IdP answered 302");
    assertThatThrownBy(() -> http.get(this.uri("/ok"), "application/json", 4))
        .isInstanceOf(IOException.class)
        .hasMessage("the IdP answer is too large");
  }

  @Test
  @DisplayName("A POST sends the headers and the body, and answers status, type and body")
  void posts() throws IOException {
    final var answer = http.post(this.uri("/ok"), Map.of("X-Test", List.of("yes")), "a=b", 1024);
    final var empty = http.post(this.uri("/empty"), Map.of(), "", 1024);

    assertThat(answer.status()).isEqualTo(200);
    assertThat(answer.contentType()).isEqualTo("text/plain");
    assertThat(answer.body()).isEqualTo("POST null yes a=b");
    assertThat(empty).isEqualTo(new SsoHttpResponse(204, null, ""));
  }

  @Test
  @DisplayName("The product's resolver decides which addresses are dialled")
  void theResolverRefuses() throws IOException {
    final DnsResolver refusing =
        new DnsResolver() {
          @Override
          public InetAddress[] resolve(final String host) throws UnknownHostException {
            throw new UnknownHostException(host + " resolves to a non-public address");
          }

          @Override
          public String resolveCanonicalHostname(final String host) {
            return host;
          }
        };

    try (var guarded = new ResolvingSsoHttpClient(refusing, Duration.ofSeconds(5), "t")) {
      assertThatThrownBy(() -> guarded.get(URI.create("http://internal.test/"), "*/*", 10))
          .isInstanceOf(UnknownHostException.class);
    }
  }

  @Test
  @DisplayName("A refusal names its failure and reason apart")
  void exceptionParts() {
    final var refused = new SsoProtocolException(SsoFailure.STATE_INVALID, "why");

    assertThat(refused.failure()).isEqualTo(SsoFailure.STATE_INVALID);
    assertThat(refused.reason()).isEqualTo("why");
    assertThat(refused).hasMessage("STATE_INVALID: why");
  }

  private URI uri(final String path) {
    return URI.create("http://127.0.0.1:" + server.getAddress().getPort() + path);
  }
}
