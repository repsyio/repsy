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
package io.repsy.os.server.protocols.nuget.protocol;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.head;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.repsy.os.AbstractIT;
import io.repsy.os.shared.repo.entities.Repo;
import io.repsy.os.shared.repo.services.RepoTxService;
import io.repsy.os.shared.user.entities.UserRole;
import io.repsy.protocols.nuget.shared.storage.services.NuGetStorageService;
import io.repsy.protocols.shared.repo.dtos.RepoType;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockPart;
import org.springframework.test.web.servlet.request.AbstractMockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** RPS-2997: a package is restored through a NuGet proxy repository. */
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@DisplayName("A NuGet proxy repository")
class NuGetProxyIT extends AbstractIT {

  private static final String SERVICE_INDEX = "/v3/index.json";
  private static final String UP_VERSIONS = "/flat/demo.pkg/index.json";
  private static final String UP_NUPKG = "/flat/demo.pkg/1.0.0/demo.pkg.1.0.0.nupkg";
  private static final String UP_NUSPEC = "/flat/demo.pkg/1.0.0/demo.pkg.nuspec";
  private static final String UP_REGISTRATION = "/reg/demo.pkg/index.json";
  private static final String UP_PAGE = "/reg/demo.pkg/page/1.0.0.json";
  private static final String UP_LEAF = "/reg/demo.pkg/1.0.0.json";
  private static final String UP_CATALOG = "/catalog/demo.pkg.1.0.0.json";

  private static final String VERSIONS = "/v3/package/demo.pkg/index.json";
  private static final String NUPKG = "/v3/package/demo.pkg/1.0.0/demo.pkg.1.0.0.nupkg";
  private static final String NUSPEC = "/v3/package/demo.pkg/1.0.0/demo.pkg.nuspec";
  private static final String REGISTRATION = "/v3/registration/demo.pkg/index.json";
  private static final String PAGE = "/v3/registration/demo.pkg/page/0.json";
  private static final String LEAF = "/v3/registration/demo.pkg/1.0.0.json";

  private static final String VERSIONS_CACHE = "versions/demo.pkg/index.json";
  private static final String NUPKG_CACHE = "packages/demo.pkg/1.0.0/demo.pkg.1.0.0.nupkg";

  @Autowired private RepoTxService repoTxService;
  @Autowired private NuGetStorageService nuGetStorageService;

  private final Map<String, byte[]> files = new ConcurrentHashMap<>();
  private final List<String> requests = new CopyOnWriteArrayList<>();
  private HttpServer upstream;
  private Repo repo;
  private String upstreamId;
  private UUID adminId;
  private String adminToken;
  private String protocolToken;
  private volatile int failure;
  private volatile long missingBytes;

  @BeforeEach
  void setUp() throws Exception {
    this.upstream =
        HttpServer.create(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0);
    this.upstream.createContext("/", this::answer);
    this.upstream.start();
    this.publishFeed();

    final var name = uniqueRepoName("nuget-proxy");
    this.nuGetStorageService.createRepo(
        this.repoTxService.createRepo(name, RepoType.NUGET, false, null).getId());
    this.repo = this.repoRepository.findByName(name).orElseThrow();
    this.adminId =
        this.userTxService
            .create(uniqueUsername("nuget-admin"), UserRole.ADMIN, VALID_PASSWORD_HASH)
            .getId();
    final var admin = this.userRepository.findById(this.adminId).orElseThrow();
    this.adminToken = this.bearerTokenFor(admin);
    this.protocolToken = this.protocolBearerTokenFor(admin);

    this.upstreamId = this.addUpstream(SERVICE_INDEX);
    this.panel(patch(this.api("/proxy")).content("{\"proxyEnabled\":true}"));
    this.panel(patch(this.api("/cache")).content("{\"cacheEnabled\":true}"));
  }

  @AfterEach
  void tearDown() {
    this.upstream.stop(0);
    this.jdbcTemplate.update("delete from repo where id = ?", this.repo.getId());
    this.deleteCommittedUsers(List.of(this.adminId));
  }

  private String host() {
    return "http://127.0.0.1:" + this.upstream.getAddress().getPort();
  }

  /** Adds the feed with this service index to the repository, after the others. */
  private String addUpstream(final String serviceIndex) throws Exception {
    final var added =
        this.panel(
            post(this.api("/proxies"))
                .content(
                    "{\"url\":\"%s%s\",\"active\":true}".formatted(this.host(), serviceIndex)));

    return JsonPath.read(added, "$.id");
  }

  private void publishUpstream(final String path, final String content) {
    this.files.put(path, content.getBytes(StandardCharsets.UTF_8));
  }

  /** The version 1.0.0 is on a page of its own, 2.0.0-beta.1 is in the index. */
  private void publishFeed() throws Exception {
    final var host = this.host();
    final var nupkg = nupkg("1.0.0");
    final var hash = MessageDigest.getInstance("SHA-512").digest(nupkg);

    this.publishUpstream(
        SERVICE_INDEX,
        """
        {"version":"3.0.0","resources":[
          {"@id":"%1$s/flat/","@type":"PackageBaseAddress/3.0.0"},
          {"@id":"%1$s/reg/","@type":"RegistrationsBaseUrl/3.6.0"}]}
        """
            .formatted(host));
    this.publishUpstream(UP_VERSIONS, "{\"versions\":[\"1.0.0\",\"2.0.0-beta.1\"]}");
    this.files.put(UP_NUPKG, nupkg);
    this.publishUpstream(UP_NUSPEC, nuspec("1.0.0"));
    this.publishUpstream(
        UP_REGISTRATION,
        """
        {"@id":"%1$s/reg/demo.pkg/index.json","count":2,"items":[
          {"@id":"%1$s%2$s","count":1,"lower":"1.0.0","upper":"1.0.0"},
          {"@id":"%1$s/reg/x#page","count":1,"lower":"2.0.0-beta.1","upper":"2.0.0-beta.1",
            "items":[%3$s]}]}
        """
            .formatted(host, UP_PAGE, item(host, "2.0.0-beta.1")));
    this.publishUpstream(
        UP_PAGE,
        "{\"@id\":\"%s%s\",\"count\":1,\"items\":[%s]}"
            .formatted(host, UP_PAGE, item(host, "1.0.0")));
    this.publishUpstream(UP_LEAF, "{\"catalogEntry\":\"%s%s\"}".formatted(host, UP_CATALOG));
    this.publishUpstream(
        UP_CATALOG,
        "{\"packageHashAlgorithm\":\"SHA512\",\"packageHash\":\"%s\"}"
            .formatted(Base64.getEncoder().encodeToString(hash)));
  }

  private static String item(final String host, final String version) {
    return """
        {"@id":"%1$s/reg/demo.pkg/%2$s.json","packageContent":"%1$s/flat/x.nupkg",
          "catalogEntry":{"@id":"%1$s/catalog/x.json","id":"Demo.Pkg","version":"%2$s",
            "listed":true,"tags":["a","b"]}}
        """
        .formatted(host, version);
  }

  private static String nuspec(final String version) {
    return """
        <?xml version="1.0" encoding="utf-8"?>
        <package xmlns="http://schemas.microsoft.com/packaging/2013/05/nuspec.xsd">
          <metadata>
            <id>Demo.Pkg</id>
            <version>%s</version>
            <authors>repsy</authors>
            <description>demo</description>
          </metadata>
        </package>
        """
        .formatted(version);
  }

  private void answer(final HttpExchange exchange) throws IOException {
    final var path = exchange.getRequestURI().getRawPath();
    this.requests.add(path);
    final var content = this.files.get(path);

    if (this.failure != 0 || content == null) {
      exchange.sendResponseHeaders(this.failure == 0 ? 404 : this.failure, -1);
    } else {
      final var length = content.length + this.missingBytes;
      exchange.sendResponseHeaders(200, length == 0 ? -1 : length);
      exchange.getResponseBody().write(content);
    }

    exchange.close();
  }

  private static byte[] nupkg(final String version) throws IOException {
    final var out = new ByteArrayOutputStream();

    try (var zip = new ZipOutputStream(out)) {
      zip.putNextEntry(new ZipEntry("Demo.Pkg.nuspec"));
      zip.write(nuspec(version).getBytes(StandardCharsets.UTF_8));
      zip.closeEntry();
    }

    return out.toByteArray();
  }

  private String api(final String suffix) {
    return "/api/repos/" + this.repo.getName() + suffix;
  }

  private String panel(final MockHttpServletRequestBuilder request) throws Exception {
    return this.perform(
            request
                .header(HttpHeaders.AUTHORIZATION, this.adminToken)
                .contentType(MediaType.APPLICATION_JSON))
        .andExpect(status().is2xxSuccessful())
        .andReturn()
        .getResponse()
        .getContentAsString();
  }

  private MockHttpServletResponse call(final AbstractMockHttpServletRequestBuilder<?> request)
      throws Exception {
    return this.mockMvc
        .perform(request.with(protocolPort()).header(HttpHeaders.AUTHORIZATION, this.protocolToken))
        .andReturn()
        .getResponse();
  }

  private String url(final String path) {
    return "/" + this.repo.getName() + path;
  }

  private int statusOf(final String path) throws Exception {
    return this.call(get(this.url(path))).getStatus();
  }

  private MockHttpServletResponse check(final String path) throws Exception {
    return this.call(head(this.url(path)));
  }

  private String text(final String path) throws Exception {
    final var response = this.call(get(this.url(path)));

    assertThat(response.getStatus()).as(path).isEqualTo(200);
    return response.getContentAsString();
  }

  private void assertNupkgServed() throws Exception {
    final var response = this.call(get(this.url(NUPKG)));

    assertThat(response.getStatus()).isEqualTo(200);
    assertThat(response.getContentAsByteArray()).isEqualTo(this.files.get(UP_NUPKG));
  }

  private Path cached(final String path) {
    return storageDirOf(this.repo).resolve(".proxy-cache").resolve(path);
  }

  private void awaitCachedNupkg() {
    await().atMost(Duration.ofSeconds(10)).until(() -> Files.exists(this.cached(NUPKG_CACHE)));
  }

  private void expire(final String path) throws IOException {
    Files.setLastModifiedTime(
        this.cached(path), FileTime.from(Instant.now().minus(Duration.ofHours(1))));
  }

  @Test
  @DisplayName(
      "a package is read from the upstream once, then from the cache, even when it is down")
  void packageIsCached() throws Exception {
    final var paths = List.of(VERSIONS, NUSPEC, REGISTRATION, PAGE, LEAF);
    final var answers = new ArrayList<String>();
    for (final var path : paths) {
      answers.add(this.text(path));
    }
    this.assertNupkgServed();
    this.awaitCachedNupkg();

    this.failure = 503;
    for (var i = 0; i < paths.size(); i++) {
      assertThat(this.text(paths.get(i))).isEqualTo(answers.get(i));
    }
    this.assertNupkgServed();
    assertThat(this.check(NUPKG).getContentLengthLong()).isEqualTo(this.files.get(UP_NUPKG).length);

    assertThat(this.requests)
        .containsExactly(
            SERVICE_INDEX,
            UP_VERSIONS,
            UP_NUSPEC,
            UP_REGISTRATION,
            UP_PAGE,
            UP_LEAF,
            UP_CATALOG,
            UP_NUPKG);
  }

  @Test
  @DisplayName("every link of a registration names this repository, a large one stays paged")
  void registrationLinks() throws Exception {
    final var index = this.text(REGISTRATION);
    final var page = this.text(PAGE);
    final var leaf = this.text(LEAF);
    final var registration = this.repo.getName() + "/v3/registration/demo.pkg/";

    assertThat(index + page + leaf).doesNotContain("127.0.0.1");
    assertThat(index)
        .contains(registration + "page/0.json", registration + "2.0.0-beta.1.json")
        .doesNotContain("demo.pkg/1.0.0.json");
    assertThat(page).contains(registration + "1.0.0.json", this.repo.getName() + NUPKG);
    assertThat(leaf).contains("\"id\":\"Demo.Pkg\"", "\"tags\":[\"a\",\"b\"]");
    assertThat(this.text("/v3/registration/demo.pkg/2.0.0-beta.1.json")).contains("2.0.0-beta.1");
    assertThat(this.statusOf("/v3/registration/demo.pkg/page/7.json")).isEqualTo(404);
    assertThat(this.statusOf("/v3/registration/demo.pkg/9.0.0.json")).isEqualTo(404);
  }

  @Test
  @DisplayName("ids are compared without case and versions are normalized")
  void spelling() throws Exception {
    assertThat(this.text("/v3/package/Demo.Pkg/index.json")).contains("2.0.0-beta.1");
    assertThat(this.statusOf("/v3/package/Demo.Pkg/1.0/Demo.Pkg.1.0.nupkg")).isEqualTo(200);
    assertThat(this.requests).contains(UP_VERSIONS, UP_NUPKG);
  }

  @Test
  @DisplayName(
      "the version list is asked for again once it is old, and served old while it is down")
  void versionListExpires() throws Exception {
    final var old = this.text(VERSIONS);
    this.publishUpstream(UP_VERSIONS, "{\"versions\":[\"3.0.0\"]}");
    assertThat(this.text(VERSIONS)).isEqualTo(old);

    this.expire(VERSIONS_CACHE);
    this.failure = 503;
    assertThat(this.text(VERSIONS)).isEqualTo(old);

    this.failure = 0;
    assertThat(this.text(VERSIONS)).isEqualTo("{\"versions\":[\"3.0.0\"]}");
  }

  @Test
  @DisplayName("the registration is asked for again once it is old, or lacks the version asked for")
  void registrationExpires() throws Exception {
    final var old = this.text(REGISTRATION);
    this.publishUpstream(
        UP_REGISTRATION, "{\"items\":[{\"items\":[%s]}]}".formatted(item("", "3.0.0")));
    assertThat(this.text(REGISTRATION)).isEqualTo(old);

    assertThat(this.text("/v3/registration/demo.pkg/3.0.0.json")).contains("3.0.0");
    assertThat(this.text(REGISTRATION)).contains("3.0.0").isNotEqualTo(old);

    this.publishUpstream(UP_REGISTRATION, "{\"items\":[]}");
    final var url = (this.host() + SERVICE_INDEX).getBytes(StandardCharsets.UTF_8);
    this.expire("registration/demo.pkg/%s.json".formatted(UUID.nameUUIDFromBytes(url)));
    assertThat(this.text(REGISTRATION)).doesNotContain("3.0.0");
  }

  @Test
  @DisplayName("the registration is the one of the other upstream once the first is removed")
  void removedUpstream() throws Exception {
    final var other = this.host() + "/other";
    this.publishUpstream(
        "/other" + SERVICE_INDEX,
        """
        {"version":"3.0.0","resources":[
          {"@id":"%1$s/flat/","@type":"PackageBaseAddress/3.0.0"},
          {"@id":"%1$s/reg/","@type":"RegistrationsBaseUrl/3.6.0"}]}
        """
            .formatted(other));
    this.publishUpstream("/other" + UP_VERSIONS, "{\"versions\":[\"7.0.0\"]}");
    this.publishUpstream(
        "/other" + UP_REGISTRATION,
        "{\"items\":[{\"items\":[%s]}]}".formatted(item(other, "7.0.0")));
    this.addUpstream("/other" + SERVICE_INDEX);
    assertThat(this.text(REGISTRATION)).contains("2.0.0-beta.1").doesNotContain("7.0.0");

    this.panel(delete(this.api("/proxies/" + this.upstreamId)));

    assertThat(this.text(REGISTRATION)).contains("7.0.0").doesNotContain("2.0.0-beta.1");
    assertThat(this.text(VERSIONS)).isEqualTo("{\"versions\":[\"7.0.0\"]}");
    assertThat(this.text("/v3/registration/demo.pkg/7.0.0.json")).contains("7.0.0");
    assertThat(this.statusOf(LEAF)).isEqualTo(404);
  }

  @Test
  @DisplayName("a version the cached list lacks is asked for again")
  void newVersion() throws Exception {
    this.text(VERSIONS);
    this.publishUpstream(UP_VERSIONS, "{\"versions\":[\"1.0.0\",\"1.1.0\"]}");
    this.publishUpstream("/flat/demo.pkg/1.1.0/demo.pkg.nuspec", nuspec("1.1.0"));

    assertThat(this.text("/v3/package/demo.pkg/1.1.0/demo.pkg.nuspec")).contains("1.1.0");
  }

  @Test
  @DisplayName("HEAD answers what the upstream has and never opens a package")
  void headDoesNotOpenThePackage() throws Exception {
    final var response = this.check(NUPKG);

    assertThat(response.getStatus()).isEqualTo(200);
    assertThat(response.containsHeader(HttpHeaders.CONTENT_LENGTH)).isFalse();
    assertThat(this.check("/v3/package/demo.pkg/9.0.0/demo.pkg.9.0.0.nupkg").getStatus())
        .isEqualTo(404);
    for (final var path : List.of(VERSIONS, NUSPEC, REGISTRATION, PAGE, LEAF)) {
      assertThat(this.check(path).getStatus()).as(path).isEqualTo(200);
    }
    assertThat(this.requests).doesNotContain(UP_NUPKG);
  }

  @ParameterizedTest
  @ValueSource(strings = {VERSIONS, NUPKG, NUSPEC, REGISTRATION, PAGE, LEAF})
  @DisplayName("what nobody has is 404, and an upstream that is down is 502, not 404")
  void missingAndUnavailable(final String path) throws Exception {
    final var feed = Map.copyOf(this.files);
    this.files.keySet().removeIf(file -> !file.equals(SERVICE_INDEX));
    assertThat(this.statusOf(path)).isEqualTo(404);

    this.files.putAll(feed);
    this.failure = 503;
    assertThat(this.statusOf(path)).isEqualTo(502);
    assertThat(this.check(path).getStatus()).isEqualTo(502);
  }

  @Test
  @DisplayName("a feed without a service index is one that cannot answer")
  void noServiceIndex() throws Exception {
    this.files.remove(SERVICE_INDEX);

    assertThat(this.statusOf(VERSIONS)).isEqualTo(502);
    assertThat(this.cached("")).doesNotExist();
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "/v3/package/demo.pkg/latest/demo.pkg.latest.nupkg",
        "/v3/package/demo.pkg/1.0.0/demo.pkg.1.0.0.symbols.nupkg",
        "/v3/package/-demo/index.json",
        "/v3/registration/-demo/index.json",
        "/v3/registration/demo.pkg/latest.json"
      })
  @DisplayName("an id, a version or a file that is not valid is not asked for upstream")
  void oddPaths(final String path) throws Exception {
    assertThat(this.statusOf(path)).isEqualTo(404);
    assertThat(this.requests).isEmpty();
  }

  @Test
  @DisplayName("the service index, search and autocomplete are those of the repository")
  void ownRoutes() throws Exception {
    assertThat(this.text(SERVICE_INDEX)).contains(this.repo.getName()).doesNotContain("127.0.0.1");
    assertThat(this.text("/v3/search?q=demo")).contains("\"totalHits\":0");
    assertThat(this.text("/v3/autocomplete?q=demo")).contains("\"totalHits\":0");
    assertThat(this.requests).isEmpty();
  }

  @Test
  @DisplayName("a package that breaks off is neither completed nor cached")
  void incompletePackage() throws Exception {
    this.text(VERSIONS);
    this.missingBytes = 5;

    assertThat(this.statusOf(NUPKG)).isEqualTo(502);
    assertThat(this.cached(NUPKG_CACHE)).doesNotExist();
  }

  @Test
  @DisplayName("a package that does not match its hash is not cached")
  void wrongPackage() throws Exception {
    this.files.put(UP_NUPKG, nupkg("1.0.0-other"));

    assertThat(this.statusOf(NUPKG)).isNotEqualTo(200);
    assertThat(this.cached(NUPKG_CACHE)).doesNotExist();
  }

  @Test
  @DisplayName("a published package hides the one of the same id upstream, every version of it")
  void publishedPackageIsNotMixed() throws Exception {
    assertThat(this.text(VERSIONS)).contains("1.0.0");
    final var push =
        multipart(HttpMethod.PUT, this.url("/v3/package/"))
            .part(new MockPart("package", "package.nupkg", nupkg("1.5.0")));
    assertThat(this.call(push).getStatus()).isEqualTo(201);
    this.requests.clear();

    assertThat(this.text(VERSIONS)).isEqualTo("{\"versions\":[\"1.5.0\"]}");
    assertThat(this.text(REGISTRATION)).contains("1.5.0").doesNotContain("2.0.0-beta.1");
    for (final var path : List.of(NUPKG, NUSPEC, PAGE, LEAF)) {
      assertThat(this.statusOf(path)).as(path).isEqualTo(404);
      assertThat(this.check(path).getStatus()).as(path).isEqualTo(404);
    }
    assertThat(this.requests).isEmpty();
  }

  @Test
  @DisplayName("without the cache every request goes to the upstream and nothing is stored")
  void withoutCache() throws Exception {
    this.panel(patch(this.api("/cache")).content("{\"cacheEnabled\":false}"));

    this.text(VERSIONS);
    this.text(VERSIONS);
    this.assertNupkgServed();

    assertThat(this.requests).filteredOn(UP_VERSIONS::equals).hasSize(3);
    assertThat(this.cached("")).doesNotExist();
  }

  @Test
  @DisplayName("an upstream that is switched off is not asked")
  void switchedOff() throws Exception {
    this.panel(patch(this.api("/proxy")).content("{\"proxyEnabled\":false}"));

    for (final var path : List.of(VERSIONS, NUPKG, REGISTRATION, PAGE, LEAF)) {
      assertThat(this.statusOf(path)).as(path).isEqualTo(404);
    }
    assertThat(this.requests).isEmpty();
  }
}
