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
package io.repsy.libs.proxy.http;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpClient.Redirect;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** RPS-2986: every hop of a proxy request is checked, not only the URL the user entered. */
class GuardedHttpClientTest {

  private static final String LOOPBACK = "127.0.0.1";
  private static final String FILE = "/file";
  private static final String AUTHORIZATION = "Authorization";

  private final List<String> requests = new CopyOnWriteArrayList<>();
  private HttpServer server;
  private int port;

  @BeforeEach
  void setUp() throws IOException {
    this.server = HttpServer.create(new InetSocketAddress(InetAddress.getByName(LOOPBACK), 0), 0);
    this.port = this.server.getAddress().getPort();
    this.server.createContext(
        FILE,
        exchange -> {
          final var authorization = exchange.getRequestHeaders().getFirst(AUTHORIZATION);
          this.requests.add(authorization == null ? "anonymous" : authorization);
          final var body = "content".getBytes(StandardCharsets.UTF_8);
          exchange.sendResponseHeaders(200, body.length);
          exchange.getResponseBody().write(body);
          exchange.close();
        });
    this.server.start();
  }

  @AfterEach
  void tearDown() {
    this.server.stop(0);
  }

  @Test
  void redirectToAForbiddenAddressIsNotFollowed() {
    // "localhost" is the same server, but only 127.0.0.1 is allow-listed.
    this.redirect("/start", "http://localhost:" + this.port + FILE);
    final var client = client(LOOPBACK);
    final var request = this.request("/start").build();

    assertThatThrownBy(() -> client.send(request, BodyHandlers.ofString()))
        .isInstanceOf(IOException.class)
        .hasMessageContaining("not allowed");
    assertThat(this.requests).isEmpty();
  }

  @Test
  void firstAddressIsCheckedToo() {
    final var client = client("example.org");
    final var request = this.request(FILE).build();

    assertThatThrownBy(() -> client.send(request, BodyHandlers.ofString()))
        .isInstanceOf(IOException.class)
        .hasMessageContaining("not allowed");
    assertThat(this.requests).isEmpty();
  }

  @Test
  void relativeRedirectIsFollowedWithTheCredentials() throws Exception {
    this.redirect("/start", FILE);

    final var response =
        client(LOOPBACK)
            .send(
                this.request("/start").header(AUTHORIZATION, "Basic x").build(),
                BodyHandlers.ofString());

    assertThat(response.body()).isEqualTo("content");
    assertThat(this.requests).containsExactly("Basic x");
  }

  @Test
  void credentialsAreNotSentToAnotherHost() throws Exception {
    this.redirect("/start", "http://localhost:" + this.port + FILE);

    final var response =
        client(LOOPBACK, "localhost")
            .send(
                this.request("/start").header(AUTHORIZATION, "Basic x").build(),
                BodyHandlers.ofString());

    assertThat(response.statusCode()).isEqualTo(200);
    assertThat(this.requests).containsExactly("anonymous");
  }

  @Test
  void redirectLoopEnds() {
    this.redirect("/loop", "/loop");
    final var client = client(LOOPBACK);
    final var request = this.request("/loop").build();

    assertThatThrownBy(() -> client.send(request, BodyHandlers.ofString()))
        .isInstanceOf(IOException.class)
        .hasMessage("Too many redirects");
  }

  @Test
  void unusableRedirectLocationFailsTheRequest() {
    this.redirect("/broken", "http://bad host/");
    this.redirect("/ftp", "ftp://127.0.0.1/file");
    final var client = client(LOOPBACK);
    final var broken = this.request("/broken").build();
    final var ftp = this.request("/ftp").build();

    assertThatThrownBy(() -> client.send(broken, BodyHandlers.ofString()))
        .isInstanceOf(IOException.class);
    assertThatThrownBy(() -> client.send(ftp, BodyHandlers.ofString()))
        .isInstanceOf(IOException.class);
  }

  @Test
  void bodyOfAFailureIsClosed() throws Exception {
    final var response =
        client(LOOPBACK).send(this.request("/missing").build(), BodyHandlers.ofInputStream());

    assertThat(response.statusCode()).isEqualTo(404);
    final var body = response.body();
    assertThatThrownBy(body::read).isInstanceOf(IOException.class);
  }

  @Test
  void downgradeToHttpIsFollowedOnlyWhenThePolicySaysSo() throws Exception {
    final var delegate = mock(HttpClient.class);
    final var redirect = response(302, Map.of("Location", List.of("http://example.org/file")));
    final var success = response(200, Map.of());
    when(delegate.<String>send(any(), any())).thenReturn(redirect, redirect, success);
    final var validator = mock(OutboundUrlValidator.class);
    final var request = HttpRequest.newBuilder(URI.create("https://example.org/start")).build();
    final var strict = new GuardedHttpClient(delegate, validator, Redirect.NORMAL);
    final var handler = BodyHandlers.ofString();

    assertThatThrownBy(() -> strict.send(request, handler))
        .isInstanceOf(IOException.class)
        .hasMessageContaining("https to http");

    final var lenient = new GuardedHttpClient(delegate, validator, Redirect.ALWAYS);

    assertThat(lenient.send(request, handler).statusCode()).isEqualTo(200);
    verify(delegate, times(3)).send(any(), any());
  }

  @Test
  void uncheckedAsynchronousCallsAreRefused() {
    final var client = client(LOOPBACK);
    final var request = this.request(FILE).build();
    final var handler = BodyHandlers.ofString();

    assertThatThrownBy(() -> client.sendAsync(request, handler))
        .isInstanceOf(UnsupportedOperationException.class);
    assertThatThrownBy(() -> client.sendAsync(request, handler, null))
        .isInstanceOf(UnsupportedOperationException.class);
  }

  private void redirect(final String path, final String location) {
    this.server.createContext(
        path,
        exchange -> {
          exchange.getResponseHeaders().add("Location", location);
          exchange.sendResponseHeaders(302, -1);
          exchange.close();
        });
  }

  private HttpRequest.Builder request(final String path) {
    return HttpRequest.newBuilder(URI.create("http://" + LOOPBACK + ":" + this.port + path))
        .timeout(Duration.ofSeconds(10));
  }

  private static HttpClient client(final String... allowedHosts) {
    final var validator = new OutboundUrlValidator(List.of(allowedHosts));

    return new GuardedHttpClientProvider(validator)
        .get(false, Duration.ofSeconds(5), Redirect.ALWAYS);
  }

  @SuppressWarnings("unchecked")
  private static HttpResponse<String> response(
      final int status, final Map<String, List<String>> headers) {
    final var response = (HttpResponse<String>) mock(HttpResponse.class);
    when(response.statusCode()).thenReturn(status);
    when(response.headers()).thenReturn(HttpHeaders.of(headers, (_, _) -> true));
    return response;
  }
}
