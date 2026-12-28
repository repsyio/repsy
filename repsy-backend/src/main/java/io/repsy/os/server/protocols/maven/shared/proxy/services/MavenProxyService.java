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
package io.repsy.os.server.protocols.maven.shared.proxy.services;

import io.repsy.libs.proxy.upstream.UpstreamClient;
import io.repsy.libs.proxy.upstream.UpstreamUnavailableException;
import io.repsy.os.server.protocols.shared.proxy.configs.ProxyProperties;
import io.repsy.os.server.protocols.shared.proxy.services.ProxyCacheService;
import io.repsy.os.server.protocols.shared.proxy.services.ProxyService;
import io.repsy.os.shared.repo.dtos.RepoInfo;
import io.repsy.protocols.maven.protocol.resources.SynthesizedFileResource;
import io.repsy.protocols.shared.storage.SpooledResource;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.io.Resource;
import org.springframework.stereotype.Service;

/**
 * What a Maven repository answers from its upstreams for a file it does not hold (RPS-2977).
 *
 * <p>A release file never changes, so the cached copy is served for ever. A file that changes
 * upstream is asked for again once it is older than the metadata TTL, and the old copy is served
 * while no upstream can answer. Its checksums are computed from the copy that is served: fetched on
 * their own they could belong to another state of the file.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class MavenProxyService {

  private static final Set<String> CHANGING_FILES =
      Set.of("maven-metadata.xml", "archetype-catalog.xml");
  private static final String LITERAL_SNAPSHOT = "-SNAPSHOT";
  private static final Map<String, String> CHECKSUMS =
      Map.of("md5", "MD5", "sha1", "SHA-1", "sha256", "SHA-256", "sha512", "SHA-512");
  private static final int BUFFER_SIZE = 64 * 1024;

  private final ProxyService proxyService;
  private final ProxyCacheService proxyCacheService;
  private final UpstreamClient upstreamClient;
  private final ProxyProperties properties;

  /**
   * The file at {@code path} from the cache or an upstream.
   *
   * @return empty when no upstream has it, or the path is a directory
   * @throws UpstreamUnavailableException when it is not cached and an upstream could not be asked
   */
  public Optional<Resource> find(final RepoInfo repoInfo, final String path) throws IOException {

    if (path.isEmpty() || path.endsWith("/")) {
      return Optional.empty();
    }

    if (!repoInfo.isCacheEnabled()) {
      return this.fetchUncached(repoInfo, path);
    }

    final var dot = path.lastIndexOf('.');
    final var algorithm = CHECKSUMS.get(path.substring(dot + 1));

    return algorithm != null && isChanging(path.substring(0, dot))
        ? this.findChecksum(repoInfo, path, dot, algorithm)
        : this.findCached(repoInfo, path);
  }

  private Optional<Resource> findChecksum(
      final RepoInfo repoInfo, final String path, final int dot, final String algorithm)
      throws IOException {

    final var file = this.findCached(repoInfo, path.substring(0, dot));

    return file.isEmpty()
        ? Optional.empty()
        : Optional.of(checksum(file.get(), algorithm, filename(path)));
  }

  private Optional<Resource> findCached(final RepoInfo repoInfo, final String path)
      throws UpstreamUnavailableException {

    final var cached = this.proxyCacheService.find(repoInfo, path);

    if (cached.isPresent() && !this.isExpired(repoInfo, path)) {
      return cached;
    }

    try {
      return this.fetchIntoCache(repoInfo, path)
          ? this.proxyCacheService.find(repoInfo, path)
          : cached;
    } catch (final UpstreamUnavailableException e) {
      if (cached.isEmpty()) {
        throw e;
      }

      log.warn("Serving the expired cached copy of {} of {}", path, repoInfo.getName());
      return cached;
    }
  }

  private boolean isExpired(final RepoInfo repoInfo, final String path) {
    return isChanging(path)
        && this.proxyCacheService.isOlderThan(repoInfo, path, this.properties.metadataTtl());
  }

  private boolean fetchIntoCache(final RepoInfo repoInfo, final String path)
      throws UpstreamUnavailableException {

    final var body = this.fetch(repoInfo, path);

    // The storage closes the stream, and keeps nothing of a download that breaks off.
    body.ifPresent(content -> this.proxyCacheService.store(repoInfo, path, content));

    return body.isPresent();
  }

  private Optional<Resource> fetchUncached(final RepoInfo repoInfo, final String path)
      throws IOException {

    final var body = this.fetch(repoInfo, path);

    if (body.isEmpty()) {
      return Optional.empty();
    }

    try (var content = body.get()) {
      return Optional.of(SpooledResource.of(content, filename(path)));
    }
  }

  private Optional<InputStream> fetch(final RepoInfo repoInfo, final String path)
      throws UpstreamUnavailableException {

    return this.upstreamClient.fetch(this.proxyService.findActiveUpstreams(repoInfo.getId()), path);
  }

  /** Metadata, and the literal name of a snapshot; a timestamped build does not change. */
  static boolean isChanging(final String path) {

    final var filename = filename(path);

    return CHANGING_FILES.contains(filename) || filename.contains(LITERAL_SNAPSHOT);
  }

  private static String filename(final String path) {
    return path.substring(path.lastIndexOf('/') + 1);
  }

  private static Resource checksum(
      final Resource file, final String algorithm, final String filename) {

    try (var in = file.getInputStream()) {
      final var digest = MessageDigest.getInstance(algorithm);
      final var buffer = new byte[BUFFER_SIZE];

      for (int read = in.read(buffer); read >= 0; read = in.read(buffer)) {
        digest.update(buffer, 0, read);
      }

      final var hex = HexFormat.of().formatHex(digest.digest());

      return new SynthesizedFileResource(hex.getBytes(StandardCharsets.US_ASCII), filename);
    } catch (final IOException e) {
      throw new UncheckedIOException(e);
    } catch (final NoSuchAlgorithmException e) {
      throw new IllegalStateException("Every Java runtime has to support " + algorithm, e);
    }
  }
}
