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
package io.repsy.os.server.protocols.ruby.shared.proxy.services;

import io.repsy.libs.proxy.upstream.Upstream;
import io.repsy.libs.proxy.upstream.UpstreamUnavailableException;
import io.repsy.os.server.protocols.shared.proxy.configs.ProxyProperties;
import io.repsy.os.server.protocols.shared.proxy.services.ProxyCacheService;
import io.repsy.os.server.protocols.shared.proxy.services.ProxyService;
import io.repsy.os.shared.repo.dtos.RepoInfo;
import io.repsy.protocols.ruby.shared.proxy.RubyUpstreamClient;
import io.repsy.protocols.ruby.shared.proxy.RubyVersionsIndex;
import io.repsy.protocols.ruby.shared.proxy.RubyVersionsMerger;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.codec.digest.DigestUtils;
import org.jspecify.annotations.Nullable;
import org.springframework.core.io.InputStreamResource;
import org.springframework.core.io.Resource;
import org.springframework.stereotype.Service;

/**
 * The {@code /versions} file of a RubyGems proxy repository (RPS-2998). That of every upstream is
 * cached as it is and joined with the gems of the repository while it is served. The one of
 * rubygems.org has tens of megabytes, so it is never held in memory, passed on while it arrives for
 * the first time, and brought up to date with its end only.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class RubyVersionsProxyService {

  private final ProxyService proxyService;
  private final ProxyCacheService proxyCacheService;
  private final RubyUpstreamClient upstreamClient;
  private final ProxyProperties properties;

  /**
   * The joined file of the repository and its upstreams.
   *
   * @param merger The gems of the repository
   * @return empty when no upstream has a compact index
   * @throws UpstreamUnavailableException when an upstream could not be asked and its file is not
   *     cached: a gem that is not listed would be missing for the client
   */
  public Optional<RubyVersionsIndex> findVersions(
      final RepoInfo repoInfo, final RubyVersionsMerger merger) throws IOException {

    final var files = new ArrayList<VersionsFile>();

    try {
      for (final var upstream : this.proxyService.findActiveUpstreams(repoInfo.getId())) {
        this.findFile(repoInfo, upstream).ifPresent(files::add);
      }

      return files.isEmpty() ? Optional.empty() : Optional.of(merge(merger, files));
    } catch (final IOException | RuntimeException e) {
      files.forEach(VersionsFile::discard);
      throw e;
    }
  }

  private static RubyVersionsIndex merge(
      final RubyVersionsMerger merger, final List<VersionsFile> files) throws IOException {

    final var contents = files.stream().map(VersionsFile::content).toList();

    return files.stream().allMatch(file -> file.arriving() == null)
        ? merger.merge(contents)
        : merger.mergeWhileRead(contents);
  }

  private Optional<VersionsFile> findFile(final RepoInfo repoInfo, final Upstream upstream)
      throws UpstreamUnavailableException {

    final var path = pathOf(upstream);
    final var cached =
        repoInfo.isCacheEnabled()
            ? this.proxyCacheService.find(repoInfo, path).map(VersionsFile::cached)
            : Optional.<VersionsFile>empty();

    if (cached.isPresent()
        && !this.proxyCacheService.isOlderThan(repoInfo, path, this.properties.metadataTtl())) {
      return cached;
    }

    try {
      return this.refresh(repoInfo, upstream, cached.orElse(null));
    } catch (final IOException e) {
      log.warn("The versions of {} could not be read: {}", upstream.url(), e.getMessage());

      return Optional.of(
          cached.orElseThrow(
              () ->
                  new UpstreamUnavailableException(
                      "The versions of an upstream could not be read", e)));
    }
  }

  /** Asks for the end of the file only when there is a copy it fits to. */
  private Optional<VersionsFile> refresh(
      final RepoInfo repoInfo, final Upstream upstream, final @Nullable VersionsFile cached)
      throws IOException {

    return cached != null && this.update(repoInfo, upstream, cached.content())
        ? this.proxyCacheService.find(repoInfo, pathOf(upstream)).map(VersionsFile::cached)
        : this.fetch(repoInfo, upstream);
  }

  private boolean update(final RepoInfo repoInfo, final Upstream upstream, final Resource copy)
      throws IOException {

    final var updated = this.upstreamClient.fetchUpdatedVersions(upstream, copy);

    if (updated.isEmpty()) {
      return false;
    }

    try (var file = updated.get()) {
      this.proxyCacheService.store(repoInfo, pathOf(upstream), file.openInputStream());
      return true;
    }
  }

  private Optional<VersionsFile> fetch(final RepoInfo repoInfo, final Upstream upstream)
      throws IOException {

    return this.upstreamClient
        .fetchVersions(upstream)
        .map(
            content ->
                repoInfo.isCacheEnabled()
                    ? this.proxyCacheService.storeWhileRead(repoInfo, pathOf(upstream), content)
                    : content)
        .map(VersionsFile::arriving);
  }

  private static String pathOf(final Upstream upstream) {
    return "versions/" + DigestUtils.sha256Hex(upstream.url());
  }

  /**
   * The file of one upstream.
   *
   * @param content The file; one that is arriving can be read once
   * @param arriving The body of the upstream, {@code null} for a cached file
   */
  private record VersionsFile(Resource content, @Nullable InputStream arriving) {

    private static VersionsFile cached(final Resource content) {
      return new VersionsFile(content, null);
    }

    private static VersionsFile arriving(final InputStream content) {
      return new VersionsFile(new InputStreamResource(content), content);
    }

    private void discard() {

      if (this.arriving == null) {
        return;
      }

      try {
        this.arriving.close();
      } catch (final IOException e) {
        log.debug("The versions of an upstream could not be closed: {}", e.getMessage());
      }
    }
  }
}
