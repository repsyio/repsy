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
package io.repsy.os.server.protocols.helm.shared.proxy.services;

import io.repsy.libs.proxy.upstream.Upstream;
import io.repsy.libs.proxy.upstream.UpstreamFile;
import io.repsy.libs.proxy.upstream.UpstreamUnavailableException;
import io.repsy.os.server.protocols.shared.proxy.configs.ProxyProperties;
import io.repsy.os.server.protocols.shared.proxy.services.ProxyCacheService;
import io.repsy.os.server.protocols.shared.proxy.services.ProxyService;
import io.repsy.os.shared.repo.dtos.RepoInfo;
import io.repsy.protocols.helm.shared.constants.HelmConstants;
import io.repsy.protocols.helm.shared.index.dtos.HelmIndexInfo;
import io.repsy.protocols.helm.shared.proxy.HelmMergedIndexInputStream;
import io.repsy.protocols.helm.shared.proxy.HelmUpstreamChart;
import io.repsy.protocols.helm.shared.proxy.HelmUpstreamClient;
import io.repsy.protocols.helm.shared.proxy.HelmUpstreamIndex;
import io.repsy.protocols.shared.storage.StreamedResource;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.codec.digest.DigestUtils;
import org.jspecify.annotations.Nullable;
import org.springframework.core.io.InputStreamResource;
import org.springframework.core.io.Resource;
import org.springframework.stereotype.Service;

/** Answers the charts a Helm proxy repository does not hold (RPS-2996). */
@Slf4j
@Service
@RequiredArgsConstructor
public class HelmProxyService {

  private static final long UNKNOWN_LENGTH = -1;

  private final ProxyService proxyService;
  private final ProxyCacheService proxyCacheService;
  private final HelmUpstreamClient upstreamClient;
  private final ProxyProperties properties;

  /**
   * The index of the repository with the charts of its upstreams, put together while it is read.
   * The index of every upstream is there before the first byte: one that lacks the charts of an
   * upstream would look complete to the client, which keeps it.
   *
   * @param own The index of the repository
   * @return empty when the repository has no active upstream
   * @throws UpstreamUnavailableException when the index of an upstream is neither cached nor
   *     answered
   */
  public Optional<Resource> findIndex(final RepoInfo repoInfo, final HelmIndexInfo own)
      throws IOException {

    final var upstreams = this.proxyService.findActiveUpstreams(repoInfo.getId());

    if (upstreams.isEmpty()) {
      return Optional.empty();
    }

    final var indexes = new ArrayList<HelmUpstreamIndex>();

    try {
      final var names = new HashSet<>(own.getEntries().keySet());

      for (final var upstream : upstreams) {
        indexes.add(this.openIndex(repoInfo, upstream, names));
      }

      return Optional.of(new InputStreamResource(new HelmMergedIndexInputStream(own, indexes)));
    } catch (final IOException | RuntimeException e) {
      closeAll(indexes);
      throw e;
    }
  }

  private static void closeAll(final List<HelmUpstreamIndex> indexes) throws IOException {
    for (final var index : indexes) {
      index.close();
    }
  }

  private HelmUpstreamIndex openIndex(
      final RepoInfo repoInfo, final Upstream upstream, final Set<String> names)
      throws IOException {

    return new HelmUpstreamIndex(
        repoInfo.isCacheEnabled()
            ? this.readCachedIndex(repoInfo, upstream)
            : this.fetchIndex(upstream),
        names);
  }

  /** The file is deleted once it is open, so nothing is left when its reader gives up. */
  private InputStream fetchIndex(final Upstream upstream) throws IOException {
    try (var file = this.upstreamClient.fetchIndex(upstream)) {
      return file.openInputStream();
    }
  }

  private InputStream readCachedIndex(final RepoInfo repoInfo, final Upstream upstream)
      throws IOException {

    final var path = indexPath(upstream);
    final var cached = this.proxyCacheService.find(repoInfo, path);

    if (cached.isPresent()
        && !this.proxyCacheService.isOlderThan(repoInfo, path, this.properties.metadataTtl())) {
      return cached.get().getInputStream();
    }

    try (var file = this.upstreamClient.fetchIndex(upstream)) {
      try (var content = file.openInputStream()) {
        this.proxyCacheService.store(repoInfo, path, content);
      }

      return file.openInputStream();
    } catch (final UpstreamUnavailableException e) {
      final var expired = cached.orElseThrow(() -> e);

      log.warn(
          "Serving the expired index of the upstream {} of {}: {}",
          upstream.url(),
          repoInfo.getName(),
          String.valueOf(e.getCause()));

      return expired.getInputStream();
    }
  }

  /**
   * A chart archive from the cache or an upstream. One of an upstream is answered while it arrives,
   * checked against the digest of the index, and cached once it is complete.
   *
   * @param names The charts the repository holds; they are its own with every version
   * @param filename The archive as the index names it
   * @return empty when no upstream has it
   * @throws UpstreamUnavailableException when it is not cached and an upstream could not be asked
   */
  public Optional<Resource> findChart(
      final RepoInfo repoInfo, final Set<String> names, final String filename) throws IOException {

    final var found = this.findIndexed(repoInfo, names, filename);

    if (found.isEmpty()) {
      return Optional.empty();
    }

    final var chart = found.get().chart();
    final var cached = this.findCachedChart(repoInfo, chart);

    return cached.isPresent()
        ? cached
        : this.upstreamClient
            .fetchChart(found.get().upstream(), chart)
            .map(file -> this.serve(repoInfo, chart, file));
  }

  /**
   * The length of what {@link #findChart} would find, without a download.
   *
   * @return empty when no upstream has the chart, a negative number when its length is not known
   */
  public OptionalLong findChartLength(
      final RepoInfo repoInfo, final Set<String> names, final String filename) throws IOException {

    final var chart =
        this.findIndexed(repoInfo, names, filename)
            .map(IndexedChart::chart)
            .filter(found -> found.url() != null);

    if (chart.isEmpty()) {
      return OptionalLong.empty();
    }

    final var cached = this.findCachedChart(repoInfo, chart.get());

    return OptionalLong.of(cached.isPresent() ? cached.get().contentLength() : UNKNOWN_LENGTH);
  }

  /**
   * The chart of the index a client gets. The name of the archive is not taken apart: a name and a
   * version can both have dashes. An index that is not expired yet is not asked for again when it
   * lacks the archive, as a client only knows the charts of the index it got from here.
   */
  private Optional<IndexedChart> findIndexed(
      final RepoInfo repoInfo, final Set<String> names, final String filename) throws IOException {

    final var taken = new HashSet<>(names);

    for (final var upstream : this.proxyService.findActiveUpstreams(repoInfo.getId())) {
      try (var index = this.openIndex(repoInfo, upstream, taken)) {
        final var chart = index.find(filename);

        if (chart.isPresent()) {
          return Optional.of(new IndexedChart(upstream, chart.get()));
        }
      }
    }

    return Optional.empty();
  }

  /** An archive is kept under its digest, so one that was replaced upstream is not mistaken. */
  private Optional<Resource> findCachedChart(
      final RepoInfo repoInfo, final HelmUpstreamChart chart) {

    final var path = chartPath(repoInfo, chart);

    return path == null ? Optional.empty() : this.proxyCacheService.find(repoInfo, path);
  }

  private Resource serve(
      final RepoInfo repoInfo, final HelmUpstreamChart chart, final UpstreamFile file) {

    final var path = chartPath(repoInfo, chart);
    final var content =
        path == null
            ? file.content()
            : this.proxyCacheService.storeWhileRead(repoInfo, path, file.content());

    return StreamedResource.of(content, file.length());
  }

  /** {@code null} when the chart is not cached. */
  private static @Nullable String chartPath(
      final RepoInfo repoInfo, final HelmUpstreamChart chart) {

    final var digest = chart.digest();

    return repoInfo.isCacheEnabled() && digest != null
        ? "charts/"
            + digest.substring(HelmConstants.SHA256_PREFIX.length())
            + HelmConstants.TGZ_EXTENSION
        : null;
  }

  private static String indexPath(final Upstream upstream) {
    return "indexes/" + DigestUtils.sha256Hex(upstream.url()) + ".gz";
  }

  /** A chart and the upstream whose index has it. */
  private record IndexedChart(Upstream upstream, HelmUpstreamChart chart) {}
}
