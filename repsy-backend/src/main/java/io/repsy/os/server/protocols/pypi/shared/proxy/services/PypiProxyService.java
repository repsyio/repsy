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
package io.repsy.os.server.protocols.pypi.shared.proxy.services;

import io.repsy.libs.proxy.upstream.UpstreamUnavailableException;
import io.repsy.os.server.protocols.shared.proxy.configs.ProxyProperties;
import io.repsy.os.server.protocols.shared.proxy.services.ProxyCacheService;
import io.repsy.os.server.protocols.shared.proxy.services.ProxyService;
import io.repsy.os.shared.repo.dtos.RepoInfo;
import io.repsy.protocols.pypi.shared.proxy.PypiIndexFile;
import io.repsy.protocols.pypi.shared.proxy.PypiUpstreamClient;
import io.repsy.protocols.pypi.shared.proxy.PypiUpstreamFile;
import io.repsy.protocols.shared.storage.StreamedResource;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.regex.Pattern;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.io.Resource;
import org.springframework.stereotype.Service;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

/** Answers the projects a PyPI proxy repository does not hold (RPS-2993). */
@Slf4j
@Service
@RequiredArgsConstructor
public class PypiProxyService {

  private static final TypeReference<List<PypiIndexFile>> INDEX = new TypeReference<>() {};

  /** A normalized name; anything else is not asked for upstream. */
  private static final Pattern NAME = Pattern.compile("[a-z0-9][a-z0-9-]*");

  private static final Pattern FILENAME = Pattern.compile("\\w[\\w.+!~-]*");
  private static final long UNKNOWN_LENGTH = -1;

  private final ProxyService proxyService;
  private final ProxyCacheService proxyCacheService;
  private final PypiUpstreamClient upstreamClient;
  private final ProxyProperties properties;
  private final ObjectMapper objectMapper;

  /**
   * The files of a project from the cache or an upstream.
   *
   * @param packageName The normalized name
   * @return empty when no upstream has the project
   * @throws UpstreamUnavailableException when it is not cached and an upstream could not be asked
   */
  public Optional<List<PypiIndexFile>> findIndex(final RepoInfo repoInfo, final String packageName)
      throws IOException {

    if (!NAME.matcher(packageName).matches()) {
      return Optional.empty();
    }

    if (!repoInfo.isCacheEnabled()) {
      return this.fetchIndex(repoInfo, packageName);
    }

    final var path = indexPath(packageName);
    final var cached = this.proxyCacheService.find(repoInfo, path);

    if (cached.isPresent()
        && !this.proxyCacheService.isOlderThan(repoInfo, path, this.properties.metadataTtl())) {
      return Optional.of(this.readIndex(cached.get()));
    }

    try {
      return this.fetchIndexIntoCache(repoInfo, packageName);
    } catch (final UpstreamUnavailableException e) {
      final var expired = this.readIndex(cached.orElseThrow(() -> e));

      log.warn("Serving the expired index of {} of {}", packageName, repoInfo.getName());
      return Optional.of(expired);
    }
  }

  private List<PypiIndexFile> readIndex(final Resource resource) throws IOException {

    try (var content = resource.getInputStream()) {
      return this.objectMapper.readValue(content, INDEX);
    }
  }

  private Optional<List<PypiIndexFile>> fetchIndexIntoCache(
      final RepoInfo repoInfo, final String packageName) throws UpstreamUnavailableException {

    final var index = this.fetchIndex(repoInfo, packageName);

    index.ifPresent(
        files ->
            this.proxyCacheService.store(
                repoInfo,
                indexPath(packageName),
                new ByteArrayInputStream(this.objectMapper.writeValueAsBytes(files))));

    return index;
  }

  private Optional<List<PypiIndexFile>> fetchIndex(
      final RepoInfo repoInfo, final String packageName) throws UpstreamUnavailableException {

    return this.upstreamClient.fetchIndex(
        this.proxyService.findActiveUpstreams(repoInfo.getId()), packageName);
  }

  /**
   * A distribution or metadata file from the cache or an upstream. One of an upstream is answered
   * while it arrives, checked against the hash of the index, and cached once it is complete.
   *
   * @param packageName The normalized name
   * @return empty when no upstream has the file
   * @throws UpstreamUnavailableException when it is not cached and an upstream could not be asked
   */
  public Optional<Resource> findFile(
      final RepoInfo repoInfo, final String packageName, final String filename) throws IOException {

    final var cached = this.findCachedFile(repoInfo, packageName, filename);

    if (cached.isPresent()) {
      return cached;
    }

    final var file = this.findIndexFile(repoInfo, packageName, filename);

    return file.isEmpty()
        ? Optional.empty()
        : this.upstreamClient
            .fetchFile(this.proxyService.findActiveUpstreams(repoInfo.getId()), file.get())
            .map(found -> this.serve(repoInfo, filePath(packageName, filename), found));
  }

  /**
   * The length of what {@link #findFile} would find, without a download.
   *
   * @return empty when no upstream has the file, a negative number when its length is not known
   */
  public OptionalLong findFileLength(
      final RepoInfo repoInfo, final String packageName, final String filename) throws IOException {

    final var cached = this.findCachedFile(repoInfo, packageName, filename);

    if (cached.isPresent()) {
      return OptionalLong.of(cached.get().contentLength());
    }

    return this.findIndexFile(repoInfo, packageName, filename)
        .map(file -> OptionalLong.of(Objects.requireNonNullElse(file.size(), UNKNOWN_LENGTH)))
        .orElseGet(OptionalLong::empty);
  }

  private Optional<Resource> findCachedFile(
      final RepoInfo repoInfo, final String packageName, final String filename) {

    return repoInfo.isCacheEnabled()
            && NAME.matcher(packageName).matches()
            && FILENAME.matcher(filename).matches()
        ? this.proxyCacheService.find(repoInfo, filePath(packageName, filename))
        : Optional.empty();
  }

  /** A file the cached index lacks may be newer than it, so the upstream is asked again. */
  private Optional<PypiIndexFile> findIndexFile(
      final RepoInfo repoInfo, final String packageName, final String filename) throws IOException {

    final var index = this.findIndex(repoInfo, packageName);
    final var file = index.flatMap(files -> PypiUpstreamClient.findFile(files, filename));

    return file.isPresent() || index.isEmpty() || !repoInfo.isCacheEnabled()
        ? file
        : this.fetchIndexIntoCache(repoInfo, packageName)
            .flatMap(files -> PypiUpstreamClient.findFile(files, filename));
  }

  private Resource serve(final RepoInfo repoInfo, final String path, final PypiUpstreamFile file) {

    final var content =
        repoInfo.isCacheEnabled() && file.checked()
            ? this.proxyCacheService.storeWhileRead(repoInfo, path, file.content())
            : file.content();

    return StreamedResource.of(content, file.length());
  }

  private static String indexPath(final String packageName) {
    return "simple/" + packageName + "/index.json";
  }

  private static String filePath(final String packageName, final String filename) {
    return "files/" + packageName + "/" + filename;
  }
}
