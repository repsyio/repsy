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
package io.repsy.os.server.protocols.golang.shared.proxy.services;

import io.repsy.libs.proxy.upstream.Upstream;
import io.repsy.libs.proxy.upstream.UpstreamUnavailableException;
import io.repsy.libs.proxy.upstream.UpstreamZipInputStream;
import io.repsy.os.server.protocols.shared.proxy.configs.ProxyProperties;
import io.repsy.os.server.protocols.shared.proxy.services.ProxyCacheService;
import io.repsy.os.server.protocols.shared.proxy.services.ProxyService;
import io.repsy.os.shared.repo.dtos.RepoInfo;
import io.repsy.protocols.golang.shared.proxy.GoProxyPath;
import io.repsy.protocols.golang.shared.proxy.GoUpstreamClient;
import io.repsy.protocols.shared.storage.StreamedResource;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.List;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.Resource;
import org.springframework.stereotype.Service;

/** Answers the modules a Go proxy repository does not hold (RPS-2994). */
@Slf4j
@Service
@RequiredArgsConstructor
public class GoProxyService {

  private static final long UNKNOWN_LENGTH = -1;

  private final ProxyService proxyService;
  private final ProxyCacheService proxyCacheService;
  private final GoUpstreamClient upstreamClient;
  private final ProxyProperties properties;

  /**
   * The file from the cache or an upstream. A zip of an upstream is answered while it arrives.
   *
   * @return empty when no upstream has it
   * @throws UpstreamUnavailableException when it is not cached and an upstream could not be asked
   */
  public Optional<Resource> find(final RepoInfo repoInfo, final GoProxyPath path)
      throws UpstreamUnavailableException {

    return path.isZip() ? this.findZip(repoInfo, path) : this.findText(repoInfo, path);
  }

  /**
   * The length of what {@link #find} would answer. A zip that is not cached is not opened for it:
   * it is there when its {@code .info} is, and its length is not known.
   *
   * @return empty when no upstream has the file, a negative number when the length is not known
   */
  public Optional<Long> findLength(final RepoInfo repoInfo, final GoProxyPath path)
      throws IOException {

    final var file = path.isZip() ? this.findCached(repoInfo, path) : this.findText(repoInfo, path);

    if (file.isPresent()) {
      return Optional.of(file.get().contentLength());
    }

    return path.isZip()
        ? this.findText(repoInfo, path.infoOfZip()).map(_ -> UNKNOWN_LENGTH)
        : Optional.empty();
  }

  private Optional<Resource> findZip(final RepoInfo repoInfo, final GoProxyPath path)
      throws UpstreamUnavailableException {

    final var cached = this.findCached(repoInfo, path);

    return cached.isPresent()
        ? cached
        : this.upstreamClient
            .fetchZip(this.upstreamsOf(repoInfo), path)
            .map(zip -> this.serve(repoInfo, path, zip));
  }

  /** Without a length nothing tells whether a zip is complete, so it is not cached. */
  private Resource serve(
      final RepoInfo repoInfo, final GoProxyPath path, final UpstreamZipInputStream zip) {

    final var content =
        repoInfo.isCacheEnabled() && zip.length() >= 0
            ? this.proxyCacheService.storeWhileRead(repoInfo, path.path(), zip)
            : zip;

    return StreamedResource.of(content, zip.length());
  }

  private Optional<Resource> findText(final RepoInfo repoInfo, final GoProxyPath path)
      throws UpstreamUnavailableException {

    final var cached = this.findCached(repoInfo, path);

    if (cached.isPresent() && !this.isExpired(repoInfo, path)) {
      return cached;
    }

    try {
      return this.fetchText(repoInfo, path);
    } catch (final UpstreamUnavailableException e) {
      final var expired = cached.orElseThrow(() -> e);

      log.warn("Serving the expired cached copy of {} of {}", path.path(), repoInfo.getName());
      return Optional.of(expired);
    }
  }

  private Optional<Resource> findCached(final RepoInfo repoInfo, final GoProxyPath path) {

    return repoInfo.isCacheEnabled()
        ? this.proxyCacheService.find(repoInfo, path.path())
        : Optional.empty();
  }

  private boolean isExpired(final RepoInfo repoInfo, final GoProxyPath path) {
    return path.changing()
        && this.proxyCacheService.isOlderThan(repoInfo, path.path(), this.properties.metadataTtl());
  }

  private Optional<Resource> fetchText(final RepoInfo repoInfo, final GoProxyPath path)
      throws UpstreamUnavailableException {

    final var text = this.upstreamClient.fetchText(this.upstreamsOf(repoInfo), path);

    if (repoInfo.isCacheEnabled()) {
      text.ifPresent(
          content ->
              this.proxyCacheService.store(
                  repoInfo, path.path(), new ByteArrayInputStream(content)));
    }

    return text.map(ByteArrayResource::new);
  }

  private List<Upstream> upstreamsOf(final RepoInfo repoInfo) {
    return this.proxyService.findActiveUpstreams(repoInfo.getId());
  }
}
