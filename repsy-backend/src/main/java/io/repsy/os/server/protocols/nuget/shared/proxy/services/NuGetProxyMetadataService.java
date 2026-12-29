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
package io.repsy.os.server.protocols.nuget.shared.proxy.services;

import io.repsy.libs.proxy.upstream.Upstream;
import io.repsy.libs.proxy.upstream.UpstreamUnavailableException;
import io.repsy.os.server.protocols.shared.proxy.configs.ProxyProperties;
import io.repsy.os.server.protocols.shared.proxy.services.ProxyCacheService;
import io.repsy.os.server.protocols.shared.proxy.services.ProxyService;
import io.repsy.os.shared.repo.dtos.RepoInfo;
import io.repsy.protocols.nuget.shared.proxy.NuGetUpstreamClient;
import io.repsy.protocols.nuget.shared.proxy.NuGetUpstreamClient.ResourceLookup;
import io.repsy.protocols.nuget.shared.proxy.NuGetUpstreamRegistrationUtils;
import io.repsy.protocols.nuget.shared.proxy.NuGetUpstreamResources;
import io.repsy.protocols.nuget.shared.proxy.NuGetUpstreamVersions;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.io.Resource;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * The documents of upstream NuGet feeds that change: service index, version list and registration
 * (RPS-2997). They are cached as the upstream wrote them and asked for again after a while; the old
 * copy is served while no upstream answers. Ids are in lower case.
 */
@Slf4j
@Service
@RequiredArgsConstructor
class NuGetProxyMetadataService {

  private final ProxyService proxyService;
  private final ProxyCacheService proxyCacheService;
  private final NuGetUpstreamClient upstreamClient;
  private final ProxyProperties properties;
  private final ObjectMapper objectMapper;

  /** Finds the resources of an upstream of the repository, from its cached service index. */
  ResourceLookup resourcesOf(final RepoInfo repoInfo) {

    return upstream ->
        this.find(
                repoInfo,
                "service-index/" + keyOf(upstream.url()) + ".json",
                NuGetUpstreamResources.class,
                () -> Optional.of(this.upstreamClient.fetchResources(upstream)))
            .orElseThrow();
  }

  /**
   * The versions of a package and the upstream they come from.
   *
   * @return empty when no upstream has the package
   * @throws UpstreamUnavailableException when it is not cached and an upstream could not be asked
   */
  Optional<NuGetUpstreamVersions> findVersions(final RepoInfo repoInfo, final String packageId)
      throws IOException {

    final var versions =
        this.find(
            repoInfo,
            versionsPath(packageId),
            NuGetUpstreamVersions.class,
            () -> this.fetchVersions(repoInfo, packageId));

    return versions.isPresent() && this.findUpstream(repoInfo, versions.get()).isEmpty()
        ? this.refreshVersions(repoInfo, packageId)
        : versions;
  }

  /** The versions as they are upstream now, such as for one the cached list lacks. */
  Optional<NuGetUpstreamVersions> refreshVersions(final RepoInfo repoInfo, final String packageId)
      throws IOException {

    final var versions = this.fetchVersions(repoInfo, packageId);

    this.store(repoInfo, versionsPath(packageId), versions);

    return versions;
  }

  private Optional<NuGetUpstreamVersions> fetchVersions(
      final RepoInfo repoInfo, final String packageId) throws UpstreamUnavailableException {

    return this.upstreamClient.fetchVersions(
        this.upstreamsOf(repoInfo), this.resourcesOf(repoInfo), packageId);
  }

  /** The upstream a package was found at; empty when it was removed or switched off since. */
  Optional<Upstream> findUpstream(final RepoInfo repoInfo, final NuGetUpstreamVersions versions) {

    return this.upstreamsOf(repoInfo).stream()
        .filter(upstream -> upstream.url().equals(versions.upstreamUrl()))
        .findFirst();
  }

  private List<Upstream> upstreamsOf(final RepoInfo repoInfo) {
    return this.proxyService.findActiveUpstreams(repoInfo.getId());
  }

  Optional<ObjectNode> findRegistrationIndex(
      final RepoInfo repoInfo, final Upstream upstream, final String packageId) throws IOException {

    return this.find(
        repoInfo,
        registrationPath(upstream, packageId),
        ObjectNode.class,
        () -> this.fetchRegistrationIndex(repoInfo, upstream, packageId));
  }

  /** The registration index as it is upstream now, such as for a version the cached one lacks. */
  Optional<ObjectNode> refreshRegistrationIndex(
      final RepoInfo repoInfo, final Upstream upstream, final String packageId) throws IOException {

    final var index = this.fetchRegistrationIndex(repoInfo, upstream, packageId);

    this.store(repoInfo, registrationPath(upstream, packageId), index);

    return index;
  }

  private Optional<ObjectNode> fetchRegistrationIndex(
      final RepoInfo repoInfo, final Upstream upstream, final String packageId)
      throws UpstreamUnavailableException {

    return this.upstreamClient.fetchRegistrationIndex(
        upstream, this.resourcesOf(repoInfo), packageId);
  }

  /**
   * A page with its versions. One that is not in the index is cached under its address and its last
   * version, so a new version is not hidden by the old page.
   */
  Optional<ObjectNode> findRegistrationPage(
      final RepoInfo repoInfo,
      final Upstream upstream,
      final String packageId,
      final ObjectNode page)
      throws IOException {

    if (NuGetUpstreamRegistrationUtils.isInline(page)) {
      return Optional.of(page);
    }

    final var address = NuGetUpstreamRegistrationUtils.addressOf(page);
    final var key = keyOf(address + " " + page.path("upper").asString(""));

    return this.find(
        repoInfo,
        "registration/" + packageId + "/pages/" + key + ".json",
        ObjectNode.class,
        () -> this.upstreamClient.fetchRegistrationPage(upstream, address));
  }

  private <T> Optional<T> find(
      final RepoInfo repoInfo, final String path, final Class<T> type, final Fetch<T> upstream)
      throws IOException {

    final var cached =
        repoInfo.isCacheEnabled()
            ? this.proxyCacheService.find(repoInfo, path)
            : Optional.<Resource>empty();

    if (cached.isPresent()
        && !this.proxyCacheService.isOlderThan(repoInfo, path, this.properties.metadataTtl())) {
      return Optional.of(this.read(cached.get(), type));
    }

    try {
      final var fetched = upstream.fetch();

      this.store(repoInfo, path, fetched);
      return fetched;
    } catch (final UpstreamUnavailableException e) {
      final var expired = this.read(cached.orElseThrow(() -> e), type);

      log.warn("Serving the expired cached copy of {} of {}", path, repoInfo.getName());
      return Optional.of(expired);
    }
  }

  private <T> T read(final Resource resource, final Class<T> type) throws IOException {

    try (var content = resource.getInputStream()) {
      return this.objectMapper.readValue(content, type);
    }
  }

  private void store(final RepoInfo repoInfo, final String path, final Optional<?> document) {

    if (repoInfo.isCacheEnabled() && document.isPresent()) {
      final var content = this.objectMapper.writeValueAsBytes(document.get());

      this.proxyCacheService.store(repoInfo, path, new ByteArrayInputStream(content));
    }
  }

  private static String versionsPath(final String packageId) {
    return "versions/" + packageId + "/index.json";
  }

  /** Names the upstream too: a package may come from another one than it did. */
  private static String registrationPath(final Upstream upstream, final String packageId) {
    return "registration/" + packageId + "/" + keyOf(upstream.url()) + ".json";
  }

  /** A file name for an address. */
  private static String keyOf(final String address) {
    return UUID.nameUUIDFromBytes(address.getBytes(StandardCharsets.UTF_8)).toString();
  }

  /** Reads a document from an upstream. */
  @FunctionalInterface
  private interface Fetch<T> {

    Optional<T> fetch() throws UpstreamUnavailableException;
  }
}
