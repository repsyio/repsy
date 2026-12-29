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
package io.repsy.os.server.protocols.npm.shared.proxy.services;

import io.repsy.libs.proxy.upstream.UpstreamUnavailableException;
import io.repsy.os.server.protocols.shared.proxy.configs.ProxyProperties;
import io.repsy.os.server.protocols.shared.proxy.services.ProxyCacheService;
import io.repsy.os.server.protocols.shared.proxy.services.ProxyService;
import io.repsy.os.shared.repo.dtos.RepoInfo;
import io.repsy.protocols.npm.shared.constants.NpmConstants;
import io.repsy.protocols.npm.shared.proxy.NpmUpstreamClient;
import io.repsy.protocols.npm.shared.proxy.NpmUpstreamTarball;
import io.repsy.protocols.npm.shared.utils.NpmMetadataUtils;
import io.repsy.protocols.shared.storage.StreamedResource;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.io.Resource;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

/** Answers the packages an npm proxy repository does not hold (RPS-2992). */
@Slf4j
@Service
@RequiredArgsConstructor
public class NpmProxyService {

  /** A package name with its scope; anything else is not asked for upstream. */
  private static final Pattern NAME = Pattern.compile("(@[\\w~-][\\w.~-]*/)?[\\w~-][\\w.~-]*");

  private static final Pattern VERSION = Pattern.compile("[\\w.+-]+");

  private final ProxyService proxyService;
  private final ProxyCacheService proxyCacheService;
  private final NpmUpstreamClient upstreamClient;
  private final ProxyProperties properties;
  private final ObjectMapper objectMapper;

  /**
   * The packument from the cache or an upstream, as the upstream wrote it.
   *
   * @param fullName The name with its scope
   * @param abbreviated Whether the install document is enough
   * @return empty when no upstream has the package
   * @throws UpstreamUnavailableException when it is not cached and an upstream could not be asked
   */
  public Optional<Map<String, Object>> findPackument(
      final RepoInfo repoInfo, final String fullName, final boolean abbreviated)
      throws IOException {

    if (!NAME.matcher(fullName).matches()) {
      return Optional.empty();
    }

    return repoInfo.isCacheEnabled()
        ? this.findCachedPackument(repoInfo, fullName, abbreviated)
        : this.fetchPackument(repoInfo, fullName, abbreviated);
  }

  private Optional<Map<String, Object>> findCachedPackument(
      final RepoInfo repoInfo, final String fullName, final boolean abbreviated)
      throws IOException {

    final var path = packumentPath(fullName, abbreviated);
    final var cached = this.proxyCacheService.find(repoInfo, path);

    if (cached.isPresent() && !this.isExpired(repoInfo, path)) {
      return Optional.of(NpmMetadataUtils.readMetadataFromResource(cached.get()));
    }

    try {
      return this.fetchIntoCache(repoInfo, fullName, abbreviated);
    } catch (final UpstreamUnavailableException e) {
      final var expired = cached.orElseThrow(() -> e);

      log.warn("Serving the expired cached copy of {} of {}", path, repoInfo.getName());
      return Optional.of(NpmMetadataUtils.readMetadataFromResource(expired));
    }
  }

  private boolean isExpired(final RepoInfo repoInfo, final String path) {
    return this.proxyCacheService.isOlderThan(repoInfo, path, this.properties.metadataTtl());
  }

  private Optional<Map<String, Object>> fetchIntoCache(
      final RepoInfo repoInfo, final String fullName, final boolean abbreviated)
      throws UpstreamUnavailableException {

    final var fetched = this.fetchPackument(repoInfo, fullName, abbreviated);

    fetched.ifPresent(
        packument ->
            this.proxyCacheService.store(
                repoInfo,
                packumentPath(fullName, abbreviated),
                new ByteArrayInputStream(this.objectMapper.writeValueAsBytes(packument))));

    return fetched;
  }

  private Optional<Map<String, Object>> fetchPackument(
      final RepoInfo repoInfo, final String fullName, final boolean abbreviated)
      throws UpstreamUnavailableException {

    return this.upstreamClient.fetchPackument(
        this.proxyService.findActiveUpstreams(repoInfo.getId()), fullName, abbreviated);
  }

  /**
   * The tarball from the cache or an upstream. One of an upstream is answered while it arrives,
   * checked against the checksum of its version, and cached once it is complete.
   *
   * @return empty when no upstream has the version
   * @throws UpstreamUnavailableException when it is not cached and an upstream could not be asked
   */
  public Optional<Resource> findTarball(
      final RepoInfo repoInfo, final String fullName, final String version) throws IOException {

    final var cached = this.findCachedTarball(repoInfo, fullName, version);

    if (cached.isPresent()) {
      return cached;
    }

    final var dist = this.findDist(repoInfo, fullName, version);

    return dist.isEmpty()
        ? Optional.empty()
        : this.upstreamClient
            .fetchTarball(this.proxyService.findActiveUpstreams(repoInfo.getId()), dist.get())
            .map(tarball -> this.serve(repoInfo, tarballPath(fullName, version), tarball));
  }

  /** Whether {@link #findTarball} would find it, without a download. */
  public boolean hasTarball(final RepoInfo repoInfo, final String fullName, final String version)
      throws IOException {

    return this.findCachedTarball(repoInfo, fullName, version).isPresent()
        || this.findDist(repoInfo, fullName, version).isPresent();
  }

  private Optional<Resource> findCachedTarball(
      final RepoInfo repoInfo, final String fullName, final String version) {

    return repoInfo.isCacheEnabled()
            && NAME.matcher(fullName).matches()
            && VERSION.matcher(version).matches()
        ? this.proxyCacheService.find(repoInfo, tarballPath(fullName, version))
        : Optional.empty();
  }

  /** A version the cached packument lacks may be newer than it, so the upstream is asked again. */
  private Optional<Map<?, ?>> findDist(
      final RepoInfo repoInfo, final String fullName, final String version) throws IOException {

    final var packument = this.findPackument(repoInfo, fullName, true);
    final var dist = packument.flatMap(found -> distOf(found, version));

    return dist.isPresent() || packument.isEmpty() || !repoInfo.isCacheEnabled()
        ? dist
        : this.fetchIntoCache(repoInfo, fullName, true).flatMap(found -> distOf(found, version));
  }

  private static Optional<Map<?, ?>> distOf(
      final Map<String, Object> packument, final String version) {

    return packument.get(NpmConstants.VERSIONS) instanceof final Map<?, ?> versions
            && versions.get(version) instanceof final Map<?, ?> found
            && found.get(NpmConstants.DIST) instanceof final Map<?, ?> dist
        ? Optional.of(dist)
        : Optional.empty();
  }

  private Resource serve(
      final RepoInfo repoInfo, final String path, final NpmUpstreamTarball tarball) {

    final var content =
        repoInfo.isCacheEnabled() && tarball.checked()
            ? this.proxyCacheService.storeWhileRead(repoInfo, path, tarball.content())
            : tarball.content();

    return StreamedResource.of(content, tarball.length());
  }

  private static String packumentPath(final String fullName, final boolean abbreviated) {
    return "packuments/" + fullName + (abbreviated ? "/install.json" : "/full.json");
  }

  private static String tarballPath(final String fullName, final String version) {
    return "tarballs/" + fullName + "/" + version + ".tgz";
  }
}
