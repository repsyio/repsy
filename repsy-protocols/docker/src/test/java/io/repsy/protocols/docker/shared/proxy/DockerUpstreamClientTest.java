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
package io.repsy.protocols.docker.shared.proxy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.repsy.libs.proxy.http.GuardedHttpClientProvider;
import io.repsy.libs.proxy.http.OutboundUrlValidator;
import io.repsy.libs.proxy.upstream.DigestMismatchException;
import io.repsy.libs.proxy.upstream.Upstream;
import io.repsy.libs.proxy.upstream.UpstreamUnavailableException;
import io.repsy.protocols.shared.utils.BlobDigests;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.json.JsonMapper;

/** RPS-2991: the registry client of a Docker proxy repository. */
@DisplayName("The client of an upstream registry")
class DockerUpstreamClientTest {

  private static final String INDEX = "{\"schemaVersion\":2,\"manifests\":[]}";
  private static final String BLOB = "blob-content";
  private static final Upstream.Credentials CREDENTIALS =
      new Upstream.Credentials("reader", "test-value");
  private static final String BASIC = "Basic cmVhZGVyOnRlc3QtdmFsdWU=";

  private final Map<String, String> files = new ConcurrentHashMap<>();
  private final List<String> requests = new CopyOnWriteArrayList<>();
  private final List<String> tokenRequests = new CopyOnWriteArrayList<>();
  private final DockerUpstreamClient client =
      new DockerUpstreamClient(
          new GuardedHttpClientProvider(new OutboundUrlValidator(List.of("127.0.0.1"))),
          new JsonMapper());

  private HttpServer server;
  private volatile String challenge = "";
  private volatile String accepted = "";
  private volatile String tokenAnswer = "{\"token\":\"t1\",\"expires_in\":300}";
  private volatile int tokenStatus = 200;
  private volatile int failure;

  @BeforeEach
  void setUp() throws Exception {
    this.server =
        HttpServer.create(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0);
    this.server.createContext("/v2/", this::answer);
    this.server.createContext("/token", this::answerToken);
    this.server.start();
  }

  @AfterEach
  void tearDown() {
    this.server.stop(0);
  }

  private void answer(final HttpExchange exchange) throws IOException {
    final var path = exchange.getRequestURI().getPath();
    final var authorization = exchange.getRequestHeaders().getFirst("Authorization");
    this.requests.add(path + " " + authorization);

    if (!this.challenge.isEmpty() && !this.accepted.equals(authorization)) {
      exchange.getResponseHeaders().add("WWW-Authenticate", this.challenge);
      send(exchange, 401, "");
    } else if (this.failure != 0) {
      send(exchange, this.failure, "");
    } else {
      final var content = this.files.get(path);
      send(exchange, content == null ? 404 : 200, content == null ? "" : content);
    }
  }

  private void answerToken(final HttpExchange exchange) throws IOException {
    this.tokenRequests.add(
        exchange.getRequestURI().getQuery()
            + " "
            + exchange.getRequestHeaders().getFirst("Authorization"));
    send(exchange, this.tokenStatus, this.tokenAnswer);
  }

  private static void send(final HttpExchange exchange, final int status, final String content)
      throws IOException {
    final var body = content.getBytes(StandardCharsets.UTF_8);
    exchange.sendResponseHeaders(status, body.length == 0 ? -1 : body.length);
    exchange.getResponseBody().write(body);
    exchange.close();
  }

  private String url(final String path) {
    return "http://127.0.0.1:" + this.server.getAddress().getPort() + path;
  }

  private Upstream upstream(final Upstream.Credentials credentials) {
    return new Upstream(this.url("/team"), false, Duration.ofSeconds(5), credentials);
  }

  private void requireToken() {
    this.challenge =
        "Bearer realm=\"%s\",service=\"registry\",scope=\"repository:team/app:pull,push\""
            .formatted(this.url("/token"));
    this.accepted = "Bearer t1";
  }

  private static String digestOf(final String content) {
    return "sha256:" + BlobDigests.sha256Hex(content.getBytes(StandardCharsets.UTF_8));
  }

  @Test
  @DisplayName("an index is answered as the upstream wrote it, by tag and by digest")
  void readsAnIndex() throws Exception {
    final var digest = digestOf(INDEX);
    this.files.put("/v2/team/app/manifests/1.0", INDEX);
    this.files.put("/v2/team/app/manifests/" + digest, INDEX);
    final var upstreams = List.of(this.upstream(null));

    final var byTag = this.client.fetchManifest(upstreams, "app", "1.0").orElseThrow();
    final var byDigest = this.client.fetchManifest(upstreams, "app", digest).orElseThrow();

    assertThat(byTag.body()).isEqualTo(INDEX);
    assertThat(byTag.mediaType()).isEqualTo("application/vnd.oci.image.index.v1+json");
    assertThat(byTag.digest()).isEqualTo(digest);
    assertThat(byDigest).isEqualTo(byTag);
    assertThat(this.client.fetchManifest(upstreams, "app", "2.0")).isEmpty();
  }

  @Test
  @DisplayName("a token is fetched for the challenge once, with the credentials, and reused")
  void reusesTheToken() throws Exception {
    this.requireToken();
    this.files.put("/v2/team/app/manifests/1.0", INDEX);
    final var upstreams = List.of(this.upstream(CREDENTIALS));

    assertThat(this.client.fetchManifest(upstreams, "app", "1.0")).isPresent();
    assertThat(this.client.fetchManifest(upstreams, "app", "1.0")).isPresent();

    assertThat(this.tokenRequests)
        .containsExactly("service=registry&scope=repository:team/app:pull,push " + BASIC);
    assertThat(this.requests).hasSize(3);
  }

  @Test
  @DisplayName("a token the upstream no longer takes is replaced")
  void replacesARefusedToken() throws Exception {
    this.requireToken();
    this.files.put("/v2/team/app/manifests/1.0", INDEX);
    final var upstreams = List.of(this.upstream(null));
    this.client.fetchManifest(upstreams, "app", "1.0");

    this.tokenAnswer = "{\"access_token\":\"t2\"}";
    this.accepted = "Bearer t2";

    assertThat(this.client.fetchManifest(upstreams, "app", "1.0")).isPresent();
    assertThat(this.tokenRequests).hasSize(2);
  }

  @Test
  @DisplayName("a registry with basic authentication gets the credentials only when it asks")
  void answersABasicChallenge() throws Exception {
    this.challenge = "Basic realm=\"registry\"";
    this.accepted = BASIC;
    this.files.put("/v2/team/app/manifests/1.0", INDEX);

    assertThat(this.client.fetchManifest(List.of(this.upstream(CREDENTIALS)), "app", "1.0"))
        .isPresent();
    assertThat(this.client.fetchManifest(List.of(this.upstream(null)), "app", "1.0")).isEmpty();
    assertThat(this.requests).first().asString().endsWith(" null");
  }

  @Test
  @DisplayName("an upstream that refuses access does not have the image")
  void refusedAccessIsEmpty() throws Exception {
    this.requireToken();
    this.tokenStatus = 401;
    final var upstreams = List.of(this.upstream(CREDENTIALS));

    assertThat(this.client.fetchManifest(upstreams, "app", "1.0")).isEmpty();

    this.challenge = "Negotiate";
    assertThat(this.client.fetchManifest(upstreams, "app", "1.0")).isEmpty();
  }

  @ParameterizedTest(name = "{0}")
  @ValueSource(strings = {"not json", "{}", "{\"token\":\"\"}"})
  @DisplayName("a token service without a usable answer is a failure, not a missing image")
  void unusableTokenAnswer(final String answer) {
    this.requireToken();
    this.tokenAnswer = answer;
    final var upstreams = List.of(this.upstream(null));

    assertThatThrownBy(() -> this.client.fetchManifest(upstreams, "app", "1.0"))
        .isInstanceOf(UpstreamUnavailableException.class);
  }

  @ParameterizedTest(name = "{0}")
  @ValueSource(strings = {"Bearer service=\"x\"", "Bearer realm=\"http://not a url\""})
  @DisplayName("a challenge without a usable token service is a failure")
  void unusableChallenge(final String value) {
    this.challenge = value;
    final var upstreams = List.of(this.upstream(null));

    assertThatThrownBy(() -> this.client.fetchManifest(upstreams, "app", "1.0"))
        .isInstanceOf(UpstreamUnavailableException.class);
  }

  @ParameterizedTest(name = "{0}")
  @ValueSource(ints = {429, 500, 503})
  @DisplayName("an upstream that could not say whether it has the image is unavailable")
  void unavailable(final int status) {
    this.failure = status;
    final var upstreams = List.of(this.upstream(null));

    assertThatThrownBy(() -> this.client.fetchManifest(upstreams, "app", "1.0"))
        .isInstanceOf(UpstreamUnavailableException.class);
  }

  @Test
  @DisplayName("the next upstream answers for one that fails")
  void asksTheNextUpstream() throws Exception {
    this.files.put("/v2/team/app/manifests/1.0", INDEX);
    final var broken = new Upstream("http://10.0.0.1", false, Duration.ofSeconds(1), null);

    assertThat(this.client.fetchManifest(List.of(broken, this.upstream(null)), "app", "1.0"))
        .isPresent();
  }

  @Test
  @DisplayName("something that is not the manifest asked for is refused")
  void refusesAWrongManifest() {
    final var digest = digestOf(INDEX);
    this.files.put("/v2/team/app/manifests/" + digest, INDEX + " ");
    this.files.put("/v2/team/app/manifests/html", "<html>sign in</html>");
    this.files.put("/v2/team/app/manifests/v1", "{\"schemaVersion\":1}");
    this.files.put("/v2/team/app/manifests/huge", " ".repeat(4 * 1024 * 1024 + 1));
    final var upstreams = List.of(this.upstream(null));

    for (final var reference : List.of(digest, "html", "v1", "huge")) {
      assertThatThrownBy(() -> this.client.fetchManifest(upstreams, "app", reference))
          .as(reference)
          .isInstanceOf(UpstreamUnavailableException.class);
    }
  }

  @Test
  @DisplayName("a blob is streamed with its length, and one that does not match never completes")
  void readsABlob() throws Exception {
    final var digest = digestOf(BLOB);
    final var other = digestOf("other");
    this.files.put("/v2/team/app/blobs/" + digest, BLOB);
    this.files.put("/v2/team/app/blobs/" + other, BLOB);
    final var upstreams = List.of(this.upstream(null));

    final var blob = this.client.fetchBlob(upstreams, "app", digest).orElseThrow();
    assertThat(blob.length()).isEqualTo(BLOB.length());
    try (var content = blob.content()) {
      assertThat(content).hasContent(BLOB);
    }

    final var wrong = this.client.fetchBlob(upstreams, "app", other).orElseThrow();
    try (var content = wrong.content()) {
      assertThatThrownBy(content::readAllBytes).isInstanceOf(DigestMismatchException.class);
    }

    assertThat(this.client.fetchBlob(upstreams, "none", digest)).isEmpty();
  }

  @Test
  @DisplayName("an answer of the token service above the limit is an upstream that cannot answer")
  void oversizedToken() {
    this.files.put("/v2/team/app/manifests/1.0", INDEX);
    this.requireToken();
    this.tokenAnswer = "{" + " ".repeat(1024 * 1024) + "\"token\":\"t1\"}";
    final var upstreams = List.of(this.upstream(null));

    assertThatThrownBy(() -> this.client.fetchManifest(upstreams, "app", "1.0"))
        .isInstanceOf(UpstreamUnavailableException.class)
        .rootCause()
        .hasMessageContaining("more than");
  }
}
