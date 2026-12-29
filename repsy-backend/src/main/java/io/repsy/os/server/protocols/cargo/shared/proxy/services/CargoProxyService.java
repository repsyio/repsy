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
package io.repsy.os.server.protocols.cargo.shared.proxy.services;

import io.repsy.libs.proxy.upstream.UpstreamUnavailableException;
import io.repsy.os.server.protocols.shared.proxy.configs.ProxyProperties;
import io.repsy.os.server.protocols.shared.proxy.services.ProxyCacheService;
import io.repsy.os.server.protocols.shared.proxy.services.ProxyService;
import io.repsy.os.shared.repo.dtos.RepoInfo;
import io.repsy.protocols.cargo.shared.proxy.CargoUpstreamClient;
import io.repsy.protocols.cargo.shared.proxy.CargoUpstreamCrate;
import io.repsy.protocols.cargo.shared.proxy.CargoUpstreamFile;
import io.repsy.protocols.cargo.shared.proxy.CargoUpstreamIndex;
import io.repsy.protocols.shared.storage.StreamedResource;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.regex.Pattern;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.io.Resource;
import org.springframework.stereotype.Service;

/** Answers the crates a Cargo proxy repository does not hold (RPS-2995). */
@Slf4j
@Service
@RequiredArgsConstructor
public class CargoProxyService {

  /** A crate name in lower case; anything else is not asked for upstream. */
  private static final Pattern NAME = Pattern.compile("[a-z0-9_][a-z0-9_-]{0,63}");

  private static final Pattern VERSION = Pattern.compile("\\w[\\w.+-]*");
  private static final long UNKNOWN_LENGTH = -1;

  private final ProxyService proxyService;
  private final ProxyCacheService proxyCacheService;
  private final CargoUpstreamClient upstreamClient;
  private final ProxyProperties properties;

  /**
   * The index of a crate from the cache or an upstream, as the upstream wrote it.
   *
   * @param requestedName The name as the client spelled it: an upstream may tell {@code -} from
   *     {@code _}
   * @return empty when no upstream has the crate
   * @throws UpstreamUnavailableException when it is not cached and an upstream could not be asked
   */
  public Optional<CargoUpstreamIndex> findIndex(final RepoInfo repoInfo, final String requestedName)
      throws IOException {

    final var name = requestedName.toLowerCase(Locale.ROOT);

    if (!NAME.matcher(name).matches()) {
      return Optional.empty();
    }

    return repoInfo.isCacheEnabled()
        ? this.findCachedIndex(repoInfo, name)
        : this.fetchIndex(repoInfo, name);
  }

  private Optional<CargoUpstreamIndex> findCachedIndex(final RepoInfo repoInfo, final String name)
      throws IOException {

    final var path = indexPath(name);
    final var cached = this.proxyCacheService.find(repoInfo, path);

    if (cached.isPresent()
        && !this.proxyCacheService.isOlderThan(repoInfo, path, this.properties.metadataTtl())) {
      return Optional.of(readIndex(cached.get()));
    }

    try {
      return this.fetchIndexIntoCache(repoInfo, name);
    } catch (final UpstreamUnavailableException e) {
      final var expired = readIndex(cached.orElseThrow(() -> e));

      log.warn("Serving the expired index of {} of {}", name, repoInfo.getName());
      return Optional.of(expired);
    }
  }

  private static CargoUpstreamIndex readIndex(final Resource resource) throws IOException {
    return CargoUpstreamIndex.parse(resource.getContentAsString(StandardCharsets.UTF_8));
  }

  private Optional<CargoUpstreamIndex> fetchIndexIntoCache(
      final RepoInfo repoInfo, final String name) throws UpstreamUnavailableException {

    final var fetched = this.fetchIndex(repoInfo, name);

    fetched.ifPresent(
        index ->
            this.proxyCacheService.store(
                repoInfo,
                indexPath(name),
                new ByteArrayInputStream(index.toText().getBytes(StandardCharsets.UTF_8))));

    return fetched;
  }

  private Optional<CargoUpstreamIndex> fetchIndex(final RepoInfo repoInfo, final String name)
      throws UpstreamUnavailableException {

    return this.upstreamClient.fetchIndex(
        this.proxyService.findActiveUpstreams(repoInfo.getId()), name);
  }

  /**
   * The {@code .crate} from the cache or an upstream. One of an upstream is answered while it
   * arrives, checked against the checksum of the index, and cached once it is complete.
   *
   * @return empty when no upstream has the version
   * @throws UpstreamUnavailableException when it is not cached and an upstream could not be asked
   */
  public Optional<Resource> findCrate(
      final RepoInfo repoInfo, final String requestedName, final String version)
      throws IOException {

    final var name = requestedName.toLowerCase(Locale.ROOT);
    final var cached = this.findCachedCrate(repoInfo, name, version);

    if (cached.isPresent()) {
      return cached;
    }

    final var crate = this.findIndexedCrate(repoInfo, name, version);

    return crate.isEmpty()
        ? Optional.empty()
        : this.upstreamClient
            .fetchCrate(this.proxyService.findActiveUpstreams(repoInfo.getId()), crate.get())
            .map(file -> this.serve(repoInfo, cratePath(name, version), file));
  }

  /**
   * The length of what {@link #findCrate} would find, without a download.
   *
   * @return empty when no upstream has the version, a negative number when its length is not known
   */
  public OptionalLong findCrateLength(
      final RepoInfo repoInfo, final String requestedName, final String version)
      throws IOException {

    final var name = requestedName.toLowerCase(Locale.ROOT);
    final var cached = this.findCachedCrate(repoInfo, name, version);

    if (cached.isPresent()) {
      return OptionalLong.of(cached.get().contentLength());
    }

    return this.findIndexedCrate(repoInfo, name, version).isPresent()
        ? OptionalLong.of(UNKNOWN_LENGTH)
        : OptionalLong.empty();
  }

  private Optional<Resource> findCachedCrate(
      final RepoInfo repoInfo, final String name, final String version) {

    return repoInfo.isCacheEnabled()
            && NAME.matcher(name).matches()
            && VERSION.matcher(version).matches()
        ? this.proxyCacheService.find(repoInfo, cratePath(name, version))
        : Optional.empty();
  }

  /** A version the cached index lacks may be newer than it, so the upstream is asked again. */
  private Optional<CargoUpstreamCrate> findIndexedCrate(
      final RepoInfo repoInfo, final String name, final String version) throws IOException {

    if (!VERSION.matcher(version).matches()) {
      return Optional.empty();
    }

    final var index = this.findIndex(repoInfo, name);
    final var crate = index.flatMap(found -> this.upstreamClient.findCrate(found, version));

    return crate.isPresent() || index.isEmpty() || !repoInfo.isCacheEnabled()
        ? crate
        : this.fetchIndexIntoCache(repoInfo, name)
            .flatMap(found -> this.upstreamClient.findCrate(found, version));
  }

  private Resource serve(final RepoInfo repoInfo, final String path, final CargoUpstreamFile file) {

    final var content =
        repoInfo.isCacheEnabled() && file.checked()
            ? this.proxyCacheService.storeWhileRead(repoInfo, path, file.content())
            : file.content();

    return StreamedResource.of(content, file.length());
  }

  private static String indexPath(final String name) {
    return "index/" + name;
  }

  private static String cratePath(final String name, final String version) {
    return "crates/" + name + "/" + version + ".crate";
  }
}
