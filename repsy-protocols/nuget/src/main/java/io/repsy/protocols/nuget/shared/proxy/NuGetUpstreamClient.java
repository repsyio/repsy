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

import io.repsy.libs.proxy.upstream.DigestCheckingInputStream;
import io.repsy.libs.proxy.upstream.LimitedInputStream;
import io.repsy.libs.proxy.upstream.Upstream;
import io.repsy.libs.proxy.upstream.UpstreamClient;
import io.repsy.libs.proxy.upstream.UpstreamClient.UpstreamCall;
import io.repsy.libs.proxy.upstream.UpstreamFile;
import io.repsy.libs.proxy.upstream.UpstreamUnavailableException;
import io.repsy.libs.proxy.upstream.UpstreamUrlUtils;
import io.repsy.libs.proxy.upstream.UpstreamZipInputStream;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.StreamSupport;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Reads packages from the upstream v3 feeds of a proxy repository (RPS-2997). The resources of a
 * feed are given to every call, so the caller decides how long it keeps them.
 */
@Slf4j
@RequiredArgsConstructor
public class NuGetUpstreamClient {

  private static final String JSON_EXTENSION = ".json";
  private static final Map<String, String> JSON_HEADERS =
      Map.of("Accept", "application/json", "Accept-Encoding", "gzip");
  private static final Set<String> HASH_ALGORITHMS = Set.of("sha256", "sha384", "sha512");

  /**
   * Far above every real document: a registration index with every version of {@code AWSSDK.Core}
   * in it would have 7 MB (December 2026).
   */
  private static final long MAX_JSON_SIZE = 32L * 1024 * 1024;

  private static final int MAX_NUSPEC_SIZE = 4 * 1024 * 1024;
  private static final int PAGE_START = 512;
  private static final String NO_SERVICE_INDEX = "The upstream has no service index";

  private final UpstreamClient upstreamClient;
  private final ObjectMapper objectMapper;

  /**
   * The resources of an upstream. Its URL is that of its service index. One that does not end with
   * {@code .json} may also be the directory it is in: {@code <url>/v3/index.json} and {@code
   * <url>/index.json} are asked for when the URL itself is not a service index.
   *
   * @throws UpstreamUnavailableException when there is no service index
   */
  public NuGetUpstreamResources fetchResources(final Upstream upstream)
      throws UpstreamUnavailableException {

    @Nullable IOException failure = null;

    for (final var address : serviceIndexAddresses(upstream.url())) {
      try {
        final var serviceIndex =
            this.fetchJson(upstream, UpstreamUrlUtils.parse(address))
                .filter(NuGetServiceIndexReader::isServiceIndex);

        if (serviceIndex.isPresent()) {
          return NuGetServiceIndexReader.read(serviceIndex.get());
        }
      } catch (final IOException e) {
        failure = e;
      }
    }

    throw failure == null
        ? new UpstreamUnavailableException(NO_SERVICE_INDEX)
        : new UpstreamUnavailableException(NO_SERVICE_INDEX, failure);
  }

  private static List<String> serviceIndexAddresses(final String url) {

    if (url.toLowerCase(Locale.ROOT).endsWith(JSON_EXTENSION)) {
      return List.of(url);
    }

    final var directory = UpstreamUrlUtils.stripTrailingSlashes(url);

    return List.of(url, directory + "/v3/index.json", directory + "/index.json");
  }

  /**
   * The versions of a package, of the first upstream that has it.
   *
   * @param upstreams The upstreams, first is asked first
   * @param packageId The id in lower case
   * @return empty when no upstream has the package
   * @throws UpstreamUnavailableException when none had it and at least one could not be asked
   */
  public Optional<NuGetUpstreamVersions> fetchVersions(
      final List<Upstream> upstreams, final ResourceLookup resources, final String packageId)
      throws UpstreamUnavailableException {

    return UpstreamClient.firstAnswer(
        upstreams,
        packageId,
        upstream ->
            this.fetchJson(upstream, resources.of(upstream).versions(packageId))
                .map(document -> versionsOf(document.path("versions")))
                .filter(versions -> !versions.isEmpty())
                .map(versions -> new NuGetUpstreamVersions(upstream.url(), versions)));
  }

  private static List<String> versionsOf(final JsonNode versions) {

    return StreamSupport.stream(versions.spliterator(), false)
        .flatMap(version -> NuGetUpstreamNames.normalizeVersion(version.asString("")).stream())
        .distinct()
        .toList();
  }

  /**
   * The registration index of a package, as the upstream wrote it.
   *
   * @param upstream The one that has the package
   * @param packageId The id in lower case
   * @return empty when the upstream has no registration of it
   */
  public Optional<ObjectNode> fetchRegistrationIndex(
      final Upstream upstream, final ResourceLookup resources, final String packageId)
      throws UpstreamUnavailableException {

    return ask(
        upstream,
        packageId,
        asked -> this.fetchJson(asked, resources.of(asked).registrationIndex(packageId)));
  }

  /**
   * A page the registration index only names, as the upstream wrote it.
   *
   * @param upstream The one that has the package
   * @param address The {@code @id} of the page
   * @return empty when there is no such page
   */
  public Optional<ObjectNode> fetchRegistrationPage(final Upstream upstream, final String address)
      throws UpstreamUnavailableException {

    return ask(upstream, address, asked -> this.fetchJson(asked, UpstreamUrlUtils.parse(address)));
  }

  /**
   * The manifest of a version.
   *
   * @param upstream The one that has the package
   * @return empty when the upstream does not have the version
   */
  public Optional<byte[]> fetchNuspec(
      final Upstream upstream, final ResourceLookup resources, final NuGetPackageFile file)
      throws UpstreamUnavailableException {

    return ask(
        upstream,
        file.nuspecPath(),
        asked -> {
          final var found =
              this.fetch(asked, resources.of(asked).file(file.nuspecPath()), Map.of());

          return found.isEmpty() ? Optional.empty() : Optional.of(readNuspec(found.get()));
        });
  }

  private static byte[] readNuspec(final UpstreamFile file) throws IOException {

    try (var content = file.content()) {
      final var nuspec = content.readNBytes(MAX_NUSPEC_SIZE + 1);

      if (nuspec.length > MAX_NUSPEC_SIZE || isPage(nuspec)) {
        throw new IOException("The upstream did not answer with a nuspec");
      }

      if (file.length() >= 0 && nuspec.length != file.length()) {
        throw new IOException("The upstream broke off");
      }

      return nuspec;
    }
  }

  /** A login page is markup too. */
  private static boolean isPage(final byte[] content) {

    final var start =
        new String(content, 0, Math.min(content.length, PAGE_START), StandardCharsets.ISO_8859_1)
            .toLowerCase(Locale.ROOT);

    return start.contains("<html") || start.contains("<!doctype html");
  }

  /**
   * The package of a version, streamed and checked on the way: against the hash of its catalog
   * entry, or without one against its announced length.
   *
   * @param upstream The one that has the package
   * @return empty when the upstream does not have the version
   */
  public Optional<NuGetUpstreamPackage> fetchPackage(
      final Upstream upstream, final ResourceLookup resources, final NuGetPackageFile file)
      throws UpstreamUnavailableException {

    return ask(
        upstream,
        file.nupkgPath(),
        asked -> {
          final var found = resources.of(asked);
          final var digest = this.findDigest(asked, found, file);
          final var answer = this.fetch(asked, found.file(file.nupkgPath()), Map.of());

          return answer.isEmpty() ? Optional.empty() : Optional.of(check(answer.get(), digest));
        });
  }

  private static NuGetUpstreamPackage check(final UpstreamFile file, final Optional<String> digest)
      throws IOException {

    final var zip = UpstreamZipInputStream.open(file.content(), file.length());

    return digest
        .map(
            expected ->
                new NuGetUpstreamPackage(
                    new DigestCheckingInputStream(zip, expected, file.length()),
                    file.length(),
                    true))
        .orElseGet(() -> new NuGetUpstreamPackage(zip, file.length(), file.length() >= 0));
  }

  /**
   * The flat container has no hash, but the catalog entry that the registration of the version
   * names may have one. It is optional in the protocol, so a feed without it is no failure.
   */
  private Optional<String> findDigest(
      final Upstream upstream,
      final NuGetUpstreamResources resources,
      final NuGetPackageFile file) {

    try {
      final var leaf = this.fetchJson(upstream, resources.registrationLeaf(file));

      return leaf.isEmpty()
          ? Optional.empty()
          : this.fetchCatalogEntry(upstream, leaf.get().path("catalogEntry"))
              .flatMap(NuGetUpstreamClient::digestOf);
    } catch (final IOException e) {
      log.debug("No hash of {}: {}", file.nupkgPath(), e.getMessage());
      return Optional.empty();
    }
  }

  /** The leaf names the catalog entry, or has it in it. */
  private Optional<JsonNode> fetchCatalogEntry(final Upstream upstream, final JsonNode entry)
      throws IOException {

    return entry.isString()
        ? this.fetchJson(upstream, UpstreamUrlUtils.parse(entry.asString()))
            .map(JsonNode.class::cast)
        : Optional.of(entry);
  }

  private static Optional<String> digestOf(final JsonNode catalogEntry) {

    final var algorithm =
        catalogEntry
            .path("packageHashAlgorithm")
            .asString("")
            .replace("-", "")
            .toLowerCase(Locale.ROOT);
    final var hash = catalogEntry.path("packageHash").asString("");

    if (hash.isEmpty() || !HASH_ALGORITHMS.contains(algorithm)) {
      return Optional.empty();
    }

    try {
      final var bytes = Base64.getDecoder().decode(hash);

      return Optional.of(algorithm + ":" + HexFormat.of().formatHex(bytes));
    } catch (final IllegalArgumentException _) {
      return Optional.empty();
    }
  }

  private Optional<ObjectNode> fetchJson(final Upstream upstream, final URI uri)
      throws IOException {

    final var file = this.fetch(upstream, uri, JSON_HEADERS);

    return file.isEmpty() ? Optional.empty() : Optional.of(this.readJson(file.get()));
  }

  private ObjectNode readJson(final UpstreamFile file) throws IOException {

    try (var content = new LimitedInputStream(file.content(), MAX_JSON_SIZE)) {
      if (this.objectMapper.readTree(content) instanceof final ObjectNode document) {
        return document;
      }
    } catch (final JacksonException e) {
      throw new IOException("The upstream did not answer with JSON", e);
    }

    throw new IOException("The upstream did not answer with a JSON document");
  }

  /** The credentials of an upstream are sent to its own origin only. */
  private Optional<UpstreamFile> fetch(
      final Upstream upstream, final URI uri, final Map<String, String> headers)
      throws IOException {

    return this.upstreamClient.fetch(
        UpstreamUrlUtils.ownerOf(List.of(upstream), uri), uri, headers);
  }

  private static <T> Optional<T> ask(
      final Upstream upstream, final String subject, final UpstreamCall<T> call)
      throws UpstreamUnavailableException {

    return UpstreamClient.firstAnswer(List.of(upstream), subject, call);
  }

  /** Finds the resources of an upstream, such as in a cache in front of {@link #fetchResources}. */
  @FunctionalInterface
  public interface ResourceLookup {

    NuGetUpstreamResources of(Upstream upstream) throws IOException;
  }
}
