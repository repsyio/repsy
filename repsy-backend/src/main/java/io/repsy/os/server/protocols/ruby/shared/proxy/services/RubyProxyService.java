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
import io.repsy.protocols.ruby.shared.proxy.RubyGemNameUtils;
import io.repsy.protocols.ruby.shared.proxy.RubyUpstreamClient;
import io.repsy.protocols.ruby.shared.proxy.RubyUpstreamFile;
import io.repsy.protocols.ruby.shared.proxy.RubyUpstreamGem;
import io.repsy.protocols.ruby.shared.proxy.RubyUpstreamInfo;
import io.repsy.protocols.shared.storage.StreamedResource;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.io.Resource;
import org.springframework.stereotype.Service;

/** Answers the gems a RubyGems proxy repository does not hold (RPS-2998). */
@Slf4j
@Service
@RequiredArgsConstructor
public class RubyProxyService {

  private static final String GEM_EXTENSION = ".gem";
  private static final String GEMS = "gems";
  private static final String GEMSPECS = "gemspecs";

  private final ProxyService proxyService;
  private final ProxyCacheService proxyCacheService;
  private final RubyUpstreamClient upstreamClient;
  private final ProxyProperties properties;

  /**
   * The {@code /info} file of a gem from the cache or an upstream, as the upstream wrote it.
   *
   * @return empty when no upstream has the gem
   * @throws UpstreamUnavailableException when it is not cached and an upstream could not be asked
   */
  public Optional<RubyUpstreamInfo> findInfo(final RepoInfo repoInfo, final String gemName)
      throws IOException {

    if (!RubyGemNameUtils.isName(gemName)) {
      return Optional.empty();
    }

    final var upstreams = this.upstreamsOf(repoInfo);

    return repoInfo.isCacheEnabled()
        ? this.findCachedInfo(repoInfo, upstreams, gemName)
        : this.upstreamClient.fetchInfo(upstreams, gemName);
  }

  private Optional<RubyUpstreamInfo> findCachedInfo(
      final RepoInfo repoInfo, final List<Upstream> upstreams, final String gemName)
      throws IOException {

    final var path = infoPath(gemName);
    final var cached = this.readInfo(repoInfo, upstreams, gemName);

    if (cached.isPresent()
        && !this.proxyCacheService.isOlderThan(repoInfo, path, this.properties.metadataTtl())) {
      return cached;
    }

    try {
      return this.fetchInfoIntoCache(repoInfo, upstreams, gemName);
    } catch (final UpstreamUnavailableException e) {
      final var expired = cached.orElseThrow(() -> e);

      log.warn("Serving the expired index of {} of {}", gemName, repoInfo.getName());
      return Optional.of(expired);
    }
  }

  /** The cached file, unless it is of an upstream that is not asked any more. */
  private Optional<RubyUpstreamInfo> readInfo(
      final RepoInfo repoInfo, final List<Upstream> upstreams, final String gemName)
      throws IOException {

    final var cached = this.proxyCacheService.find(repoInfo, infoPath(gemName));

    if (cached.isEmpty()) {
      return Optional.empty();
    }

    final var info =
        RubyUpstreamInfo.parse(gemName, cached.get().getContentAsString(StandardCharsets.UTF_8));

    return upstreams.stream().anyMatch(upstream -> upstream.url().equals(info.upstreamUrl()))
        ? Optional.of(info)
        : Optional.empty();
  }

  private Optional<RubyUpstreamInfo> fetchInfoIntoCache(
      final RepoInfo repoInfo, final List<Upstream> upstreams, final String gemName)
      throws UpstreamUnavailableException {

    final var fetched = this.upstreamClient.fetchInfo(upstreams, gemName);

    fetched.ifPresent(
        info ->
            this.proxyCacheService.store(
                repoInfo,
                infoPath(gemName),
                new ByteArrayInputStream(info.toText().getBytes(StandardCharsets.UTF_8))));

    return fetched;
  }

  /**
   * The {@code .gem} from the cache or an upstream. One of an upstream is answered while it
   * arrives, checked against the checksum of the index, and cached once it is complete.
   *
   * @param gemNames The names it may belong to, see {@link RubyGemNameUtils#candidatesOf}
   * @return empty when no upstream has it
   * @throws UpstreamUnavailableException when it is not cached and an upstream could not be asked
   */
  public Optional<Resource> findGem(
      final RepoInfo repoInfo, final List<String> gemNames, final String filename)
      throws IOException {

    final var cached = this.findCached(repoInfo, GEMS, gemNames, filename);

    if (cached.isPresent()) {
      return cached;
    }

    final var gem = this.findIndexedGem(repoInfo, gemNames, fullNameOf(filename));

    return gem.isEmpty()
        ? Optional.empty()
        : this.upstreamClient
            .fetchGem(this.upstreamsOf(repoInfo), gem.get())
            .map(file -> this.serve(repoInfo, filePath(GEMS, gem.get().gemName(), filename), file));
  }

  /** Whether {@link #findGem} would find the file, without a download. */
  public boolean hasGem(final RepoInfo repoInfo, final List<String> gemNames, final String filename)
      throws IOException {

    return this.findCached(repoInfo, GEMS, gemNames, filename).isPresent()
        || this.findIndexedGem(repoInfo, gemNames, fullNameOf(filename)).isPresent();
  }

  private static String fullNameOf(final String filename) {
    return filename.substring(0, filename.length() - GEM_EXTENSION.length());
  }

  private Resource serve(final RepoInfo repoInfo, final String path, final RubyUpstreamFile file) {

    final var content =
        repoInfo.isCacheEnabled() && file.checked()
            ? this.proxyCacheService.storeWhileRead(repoInfo, path, file.content())
            : file.content();

    return StreamedResource.of(content, file.length());
  }

  /**
   * The gemspec of a version from the cache or an upstream, which never changes.
   *
   * @param gemNames The names it may belong to
   * @param fullName {@code <name>-<version>[-<platform>]}
   * @return The Marshal bytes, empty when no upstream has it
   * @throws UpstreamUnavailableException when it is not cached and an upstream could not be asked
   */
  public Optional<byte[]> findGemspec(
      final RepoInfo repoInfo, final List<String> gemNames, final String fullName)
      throws IOException {

    final var cached = this.findCached(repoInfo, GEMSPECS, gemNames, fullName);

    if (cached.isPresent()) {
      return Optional.of(cached.get().getContentAsByteArray());
    }

    final var gem = this.findIndexedGem(repoInfo, gemNames, fullName);

    if (gem.isEmpty()) {
      return Optional.empty();
    }

    final var gemspec = this.upstreamClient.fetchGemspec(this.upstreamsOf(repoInfo), gem.get());

    if (repoInfo.isCacheEnabled()) {
      final var path = filePath(GEMSPECS, gem.get().gemName(), fullName);

      gemspec.ifPresent(
          content ->
              this.proxyCacheService.store(repoInfo, path, new ByteArrayInputStream(content)));
    }

    return gemspec;
  }

  private Optional<Resource> findCached(
      final RepoInfo repoInfo,
      final String directory,
      final List<String> gemNames,
      final String filename) {

    return repoInfo.isCacheEnabled()
        ? gemNames.stream()
            .flatMap(
                gemName ->
                    this.proxyCacheService
                        .find(repoInfo, filePath(directory, gemName, filename))
                        .stream())
            .findFirst()
        : Optional.empty();
  }

  /** The version of the first name whose index has it. */
  public Optional<RubyUpstreamGem> findIndexedGem(
      final RepoInfo repoInfo, final List<String> gemNames, final String fullName)
      throws IOException {

    for (final var gemName : gemNames) {
      final var gem = this.findIndexedGem(repoInfo, gemName, fullName);

      if (gem.isPresent()) {
        return gem;
      }
    }

    return Optional.empty();
  }

  /** A version the cached index lacks may be newer than it, so the upstream is asked again. */
  private Optional<RubyUpstreamGem> findIndexedGem(
      final RepoInfo repoInfo, final String gemName, final String fullName) throws IOException {

    final var info = this.findInfo(repoInfo, gemName);
    final var gem = info.flatMap(found -> found.findGem(fullName));

    return gem.isPresent() || info.isEmpty() || !repoInfo.isCacheEnabled()
        ? gem
        : this.fetchInfoIntoCache(repoInfo, this.upstreamsOf(repoInfo), gemName)
            .flatMap(found -> found.findGem(fullName));
  }

  private List<Upstream> upstreamsOf(final RepoInfo repoInfo) {
    return this.proxyService.findActiveUpstreams(repoInfo.getId());
  }

  private static String filePath(
      final String directory, final String gemName, final String filename) {
    return String.join("/", directory, gemName, filename);
  }

  private static String infoPath(final String gemName) {
    return "info/" + gemName;
  }
}
