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
package io.repsy.protocols.nuget.shared.proxy;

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

@DisplayName("Reading a package from the upstream NuGet feeds")
class NuGetUpstreamClientTest {

  private static final String HOST = "127.0.0.1";
  private static final byte[] NUPKG = "PK-package".getBytes(StandardCharsets.UTF_8);
  private static final String NUPKG_PATH = "/flat/demo/1.0.0/demo.1.0.0.nupkg";
  private static final String NUSPEC_PATH = "/flat/demo/1.0.0/demo.nuspec";
  private static final String LEAF_PATH = "/reg/demo/1.0.0.json";
  private static final String CATALOG_PATH = "/catalog/demo.json";
  private static final NuGetPackageFile FILE = new NuGetPackageFile("demo", "1.0.0");

  /** Every request: its path and its credentials. */
  private final List<String> requests = new CopyOnWriteArrayList<>();

  private final NuGetUpstreamClient client =
      new NuGetUpstreamClient(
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

  private void answer(
      final String path, final int status, final byte[] body, final @Nullable String encoding) {
    this.server.createContext(
        path,
        exchange -> {
          final var isFile = exchange.getRequestURI().getPath().equals(path);
          this.requests.add(path + " " + exchange.getRequestHeaders().getFirst("Authorization"));
          if (encoding != null) {
            exchange.getResponseHeaders().add("Content-Encoding", encoding);
          }
          exchange.sendResponseHeaders(isFile ? status : 404, isFile ? body.length : -1);
          if (isFile) {
            exchange.getResponseBody().write(body);
          }
          exchange.close();
        });
  }

  private void answer(final String path, final String body) {
    this.answer(path, 200, body.getBytes(StandardCharsets.UTF_8), null);
  }

  private String url(final String host, final String path) {
    return "http://" + host + ":" + this.server.getAddress().getPort() + path;
  }

  private Upstream upstream(final String path, final @Nullable String username) {
    final var credentials =
        username == null ? null : new Upstream.Credentials(username, "test-only");
    return new Upstream(this.url(HOST, path), false, Duration.ofSeconds(5), credentials);
  }

  private Upstream upstream() {
    return this.upstream("/v3/index.json", null);
  }

  private NuGetUpstreamResources resources(final Upstream ignored) {
    return new NuGetUpstreamResources(this.url(HOST, "/flat/"), this.url(HOST, "/reg"));
  }

  private static String hash(final byte[] content) throws Exception {
    return Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-512").digest(content));
  }

  private static String catalogEntry(final String algorithm, final String hash) {
    return "{\"packageHashAlgorithm\":\"%s\",\"packageHash\":\"%s\"}".formatted(algorithm, hash);
  }

  private NuGetUpstreamPackage fetchPackage() throws IOException {
    return this.client.fetchPackage(this.upstream(), this::resources, FILE).orElseThrow();
  }

  @Test
  @DisplayName("the resources are found by type, the registrations with SemVer 2.0.0 first")
  void resourcesAreFound() throws Exception {
    this.answer(
        "/v3/index.json",
        """
        {"version":"3.0.0","resources":[
          {"@id":"https://a.test/search","@type":"SearchQueryService"},
          {"@id":"https://a.test/semver1/","@type":"RegistrationsBaseUrl"},
          {"@id":"https://a.test/gz-semver1/","@type":"RegistrationsBaseUrl/3.4.0"},
          {"@id":"https://a.test/semver2/","@type":["Other","RegistrationsBaseUrl/3.6.0"]},
          {"@id":"https://b.test/flat/","@type":"PackageBaseAddress/3.0.0"}]}
        """);

    assertThat(this.client.fetchResources(this.upstream()))
        .isEqualTo(new NuGetUpstreamResources("https://b.test/flat/", "https://a.test/semver2/"));
  }

  @Test
  @DisplayName("a feed with another version of a resource is read, a missing one is null")
  void otherResources() throws Exception {
    this.answer(
        "/v3/index.json",
        """
        {"resources":[{"@id":"https://a.test/reg","@type":"RegistrationsBaseUrl/3.0.0-rc"},
          {"@id":"https://a.test/x","@type":"PackageBaseAddressOther"}]}
        """);

    assertThat(this.client.fetchResources(this.upstream()))
        .isEqualTo(new NuGetUpstreamResources(null, "https://a.test/reg"));
  }

  @ParameterizedTest
  @CsvSource({
    "/v3/index.json, /v3/index.json",
    "'', /v3/index.json",
    "/, /v3/index.json",
    "/v3, /v3/index.json",
    "/v3/, /v3/index.json",
    "/nuget/hosted, /nuget/hosted/index.json",
    "/api/nuget/v3/feed, /api/nuget/v3/feed"
  })
  @DisplayName("the URL is that of the service index or of the directory it is in")
  void urlSpellings(final String url, final String serviceIndex) throws Exception {
    this.answer(serviceIndex, "{\"resources\":[]}");

    assertThat(this.client.fetchResources(this.upstream(url, null)))
        .isEqualTo(new NuGetUpstreamResources(null, null));
  }

  @ParameterizedTest
  @ValueSource(strings = {"<html>Sign in</html>", "[]", "{\"other\":1}", ""})
  @DisplayName("an upstream without a service index cannot answer")
  void noServiceIndex(final String body) {
    this.answer("/v3/index.json", 200, body.getBytes(StandardCharsets.UTF_8), null);
    final var upstream = this.upstream();

    assertThatThrownBy(() -> this.client.fetchResources(upstream))
        .isInstanceOf(UpstreamUnavailableException.class);
  }

  @Test
  @DisplayName("the versions are normalized and those that are none left out")
  void versions() throws Exception {
    this.answer("/flat/demo/index.json", "{\"versions\":[\"1.0\",\"1.0.0-RC\",\"../x\",\"x\"]}");
    final var upstream = this.upstream();

    assertThat(this.client.fetchVersions(List.of(upstream), this::resources, "demo"))
        .contains(new NuGetUpstreamVersions(upstream.url(), List.of("1.0.0", "1.0.0-rc")));
    assertThat(this.client.fetchVersions(List.of(upstream), this::resources, "other")).isEmpty();
  }

  @Test
  @DisplayName("a feed without the resource cannot say whether it has the package")
  void missingResource() {
    final var upstreams = List.of(this.upstream());

    assertThatThrownBy(
            () ->
                this.client.fetchVersions(
                    upstreams, _ -> new NuGetUpstreamResources(null, null), "demo"))
        .isInstanceOf(UpstreamUnavailableException.class);
  }

  @Test
  @DisplayName("a registration is read compressed, and a page by its address")
  void registration() throws Exception {
    final var compressed = new ByteArrayOutputStream();
    try (var gzip = new GZIPOutputStream(compressed)) {
      gzip.write("{\"count\":1}".getBytes(StandardCharsets.UTF_8));
    }
    this.answer("/reg/demo/index.json", 200, compressed.toByteArray(), "gzip");
    this.answer("/reg/demo/page/1.json", "{\"count\":2}");

    final var index =
        this.client.fetchRegistrationIndex(this.upstream(), this::resources, "demo").orElseThrow();
    final var page =
        this.client
            .fetchRegistrationPage(this.upstream(), this.url(HOST, "/reg/demo/page/1.json"))
            .orElseThrow();

    assertThat(index.path("count").asInt()).isEqualTo(1);
    assertThat(page.path("count").asInt()).isEqualTo(2);
  }

  @Test
  @DisplayName("credentials go to the origin of the upstream only, also for its resources")
  void credentials() throws Exception {
    this.answer("/flat/demo/index.json", "{\"versions\":[\"1.0.0\"]}");
    final var upstreams = List.of(this.upstream("/v3/index.json", "alice"));

    this.client.fetchVersions(upstreams, this::resources, "demo");
    this.client.fetchVersions(
        upstreams, _ -> new NuGetUpstreamResources(this.url("localhost", "/flat"), null), "demo");

    assertThat(this.requests).hasSize(2);
    assertThat(this.requests.getFirst()).startsWith("/flat/demo/index.json Basic ");
    assertThat(this.requests.getLast()).isEqualTo("/flat/demo/index.json null");
  }

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  @DisplayName("a package is checked against the hash of its catalog entry")
  void hashIsChecked(final boolean inline) throws Exception {
    final var entry = catalogEntry("SHA512", hash(NUPKG));
    final var link = "\"" + this.url(HOST, CATALOG_PATH) + "\"";
    this.answer(LEAF_PATH, "{\"catalogEntry\":%s}".formatted(inline ? entry : link));
    this.answer(CATALOG_PATH, entry);
    this.answer(NUPKG_PATH, 200, NUPKG, null);

    final var found = this.fetchPackage();

    assertThat(found.checked()).isTrue();
    assertThat(found.length()).isEqualTo(NUPKG.length);
    assertThat(found.content().readAllBytes()).isEqualTo(NUPKG);
  }

  @Test
  @DisplayName("a package with another hash fails at its end")
  void wrongHash() throws Exception {
    final var entry = catalogEntry("SHA512", hash("other".getBytes(StandardCharsets.UTF_8)));
    this.answer(LEAF_PATH, "{\"catalogEntry\":%s}".formatted(entry));
    this.answer(NUPKG_PATH, 200, NUPKG, null);

    try (var content = this.fetchPackage().content()) {
      assertThatThrownBy(content::readAllBytes).isInstanceOf(DigestMismatchException.class);
    }
  }

  @ParameterizedTest
  @CsvSource({"SHA512,''", "MD5,abcd", "SHA512,%%%"})
  @DisplayName("without a usable hash the announced length is what is checked")
  void noHash(final String algorithm, final String hash) throws Exception {
    this.answer(LEAF_PATH, "{\"catalogEntry\":%s}".formatted(catalogEntry(algorithm, hash)));
    this.answer(NUPKG_PATH, 200, NUPKG, null);

    final var found = this.fetchPackage();

    assertThat(found.checked()).isTrue();
    assertThat(found.content().readAllBytes()).isEqualTo(NUPKG);
  }

  @Test
  @DisplayName("a feed whose registration fails still answers the package")
  void hashFails() throws Exception {
    this.answer(LEAF_PATH, 500, new byte[] {1}, null);
    this.answer(NUPKG_PATH, 200, NUPKG, null);

    assertThat(this.fetchPackage().content().readAllBytes()).isEqualTo(NUPKG);
  }

  @Test
  @DisplayName("a package without a hash and a length cannot be checked")
  void unchecked() throws Exception {
    this.server.createContext(
        NUPKG_PATH,
        exchange -> {
          exchange.sendResponseHeaders(200, 0);
          exchange.getResponseBody().write(NUPKG);
          exchange.close();
        });

    final var found = this.fetchPackage();

    assertThat(found.checked()).isFalse();
    assertThat(found.length()).isNegative();
  }

  @Test
  @DisplayName("a page in place of a file is an upstream that cannot answer, a missing one is none")
  void pageOrMissing() throws Exception {
    final var upstream = this.upstream();
    assertThat(this.client.fetchPackage(upstream, this::resources, FILE)).isEmpty();
    assertThat(this.client.fetchNuspec(upstream, this::resources, FILE)).isEmpty();

    this.answer(NUPKG_PATH, "<html>Sign in</html>");
    this.answer(NUSPEC_PATH, "<!DOCTYPE html><html>Sign in</html>");

    assertThatThrownBy(() -> this.client.fetchPackage(upstream, this::resources, FILE))
        .isInstanceOf(UpstreamUnavailableException.class);
    assertThatThrownBy(() -> this.client.fetchNuspec(upstream, this::resources, FILE))
        .isInstanceOf(UpstreamUnavailableException.class);
  }

  @Test
  @DisplayName("a nuspec is read as it is")
  void nuspec() throws Exception {
    this.answer(NUSPEC_PATH, "<?xml version=\"1.0\"?><package/>");

    assertThat(this.client.fetchNuspec(this.upstream(), this::resources, FILE).orElseThrow())
        .asString(StandardCharsets.UTF_8)
        .endsWith("<package/>");
  }

  @Test
  @DisplayName("a document that inflates above the limit is an upstream that cannot answer")
  void oversizedDocument() throws Exception {
    final var compressed = new ByteArrayOutputStream();
    final var spaces = " ".repeat(1024 * 1024).getBytes(StandardCharsets.UTF_8);
    try (var gzip = new GZIPOutputStream(compressed)) {
      gzip.write("{\"count\":1".getBytes(StandardCharsets.UTF_8));
      for (var i = 0; i < 33; i++) {
        gzip.write(spaces);
      }
      gzip.write('}');
    }
    this.answer("/reg/demo/index.json", 200, compressed.toByteArray(), "gzip");
    final var upstream = this.upstream();

    assertThatThrownBy(() -> this.client.fetchRegistrationIndex(upstream, this::resources, "demo"))
        .isInstanceOf(UpstreamUnavailableException.class)
        .rootCause()
        .hasMessageContaining("more than");
  }
}
