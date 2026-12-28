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
package io.repsy.os.server.protocols.docker.shared.proxy.services;

import io.repsy.libs.protocol.router.ProtocolContext;
import io.repsy.libs.proxy.upstream.UpstreamUnavailableException;
import io.repsy.os.config.async.MaintenanceTaskExecutorConfig;
import io.repsy.os.server.protocols.shared.proxy.configs.ProxyProperties;
import io.repsy.os.server.protocols.shared.proxy.services.ProxyCacheService;
import io.repsy.os.server.protocols.shared.proxy.services.ProxyService;
import io.repsy.os.shared.repo.dtos.RepoInfo;
import io.repsy.protocols.docker.shared.proxy.DockerProxyManifestUtils;
import io.repsy.protocols.docker.shared.proxy.DockerUpstreamClient;
import io.repsy.protocols.docker.shared.proxy.UpstreamBlob;
import io.repsy.protocols.docker.shared.tag.dtos.ManifestDetails;
import io.repsy.protocols.oci.dtos.OciManifestInfo;
import io.repsy.protocols.oci.utils.OciDigestUtils;
import io.repsy.protocols.shared.storage.EncryptedTempFile;
import io.repsy.protocols.shared.storage.SpoolingInputStream;
import io.repsy.protocols.shared.storage.StreamedResource;
import io.repsy.protocols.shared.utils.BlobDigests;
import io.repsy.protocols.shared.utils.ProtocolContextUtils;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.Executor;
import java.util.regex.Pattern;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.io.Resource;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

/**
 * What a Docker repository answers from its upstreams for an image it does not hold (RPS-2991).
 *
 * <p>Content named by its digest never changes, so its cached copy is served for ever. A tag moves:
 * it is asked for again once its copy is older than the metadata TTL, and the old copy is served
 * while no upstream can answer.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class DockerProxyService {

  /** A tag of the distribution specification; anything else is not asked for upstream. */
  private static final Pattern TAG = Pattern.compile("\\w[\\w.-]{0,127}");

  private final ProxyService proxyService;
  private final ProxyCacheService proxyCacheService;
  private final DockerUpstreamClient upstreamClient;
  private final ProxyProperties properties;
  private final ObjectMapper objectMapper;

  @Qualifier(MaintenanceTaskExecutorConfig.BEAN_NAME)
  private final Executor maintenanceTaskExecutor;

  /**
   * The manifest or index from the cache or an upstream.
   *
   * @param reference A tag or a digest
   * @return empty when the repository is no proxy, or no upstream has it
   * @throws UpstreamUnavailableException when it is not cached and an upstream could not be asked
   */
  public Optional<OciManifestInfo> findManifest(
      final ProtocolContext context, final String imageName, final String reference)
      throws IOException {

    final var repoInfo = repoOf(context);
    final var isDigest = BlobDigests.isSupported(reference);

    if (!repoInfo.isProxyEnabled() || !(isDigest || TAG.matcher(reference).matches())) {
      return Optional.empty();
    }

    final var manifest =
        repoInfo.isCacheEnabled()
            ? this.findCachedManifest(repoInfo, imageName, reference, isDigest)
            : this.fetchManifest(repoInfo, imageName, reference);

    return manifest.map(
        found -> new OciManifestInfo(found.mediaType(), found.body(), found.digest()));
  }

  private Optional<ManifestDetails> findCachedManifest(
      final RepoInfo repoInfo,
      final String imageName,
      final String reference,
      final boolean isDigest)
      throws IOException {

    final var path = manifestPath(imageName, reference);
    final var cached = this.proxyCacheService.find(repoInfo, path);

    if (cached.isPresent() && (isDigest || !this.isExpired(repoInfo, path))) {
      return Optional.of(this.read(cached.get(), reference));
    }

    try {
      final var fetched = this.fetchManifest(repoInfo, imageName, reference);
      fetched.ifPresent(manifest -> this.store(repoInfo, path, manifest));

      return fetched;
    } catch (final UpstreamUnavailableException e) {
      if (cached.isEmpty()) {
        throw e;
      }

      log.warn("Serving the expired cached copy of {} of {}", path, repoInfo.getName());
      return Optional.of(this.read(cached.get(), reference));
    }
  }

  private boolean isExpired(final RepoInfo repoInfo, final String path) {
    return this.proxyCacheService.isOlderThan(repoInfo, path, this.properties.metadataTtl());
  }

  private Optional<ManifestDetails> fetchManifest(
      final RepoInfo repoInfo, final String imageName, final String reference)
      throws UpstreamUnavailableException {

    return this.upstreamClient.fetchManifest(
        this.proxyService.findActiveUpstreams(repoInfo.getId()), imageName, reference);
  }

  private ManifestDetails read(final Resource cached, final String reference) throws IOException {

    return DockerProxyManifestUtils.read(
        this.objectMapper, reference, cached.getContentAsString(StandardCharsets.UTF_8));
  }

  /** Also under its digest: a client asks for the digest of a tag next. */
  private void store(final RepoInfo repoInfo, final String path, final ManifestDetails manifest) {

    final var body = manifest.body().getBytes(StandardCharsets.UTF_8);

    for (final var target : new TreeSet<>(List.of(path, manifestPath(manifest.digest())))) {
      this.proxyCacheService.store(repoInfo, target, new ByteArrayInputStream(body));
    }
  }

  /**
   * The blob from the cache or an upstream. One of an upstream is answered while it arrives,
   * checked against its digest, and cached once it is complete.
   *
   * @return empty when the repository is no proxy, or no upstream has it
   * @throws UpstreamUnavailableException when it is not cached and an upstream could not be asked
   */
  public Optional<Resource> findBlob(
      final ProtocolContext context, final String imageName, final String digest)
      throws UpstreamUnavailableException {

    final var repoInfo = repoOf(context);

    if (!repoInfo.isProxyEnabled()) {
      return Optional.empty();
    }

    final var path = "blobs/" + OciDigestUtils.normalize(digest);

    if (repoInfo.isCacheEnabled()) {
      final var cached = this.proxyCacheService.find(repoInfo, path);

      if (cached.isPresent()) {
        return cached;
      }
    }

    return this.upstreamClient
        .fetchBlob(this.proxyService.findActiveUpstreams(repoInfo.getId()), imageName, digest)
        .map(blob -> StreamedResource.of(this.contentOf(repoInfo, path, blob), blob.length()));
  }

  /** A blob that cannot be copied is still served, only not cached. */
  private InputStream contentOf(
      final RepoInfo repoInfo, final String path, final UpstreamBlob blob) {

    if (!repoInfo.isCacheEnabled()) {
      return blob.content();
    }

    try {
      return new SpoolingInputStream(
          blob.content(),
          file -> this.maintenanceTaskExecutor.execute(() -> this.storeBlob(repoInfo, path, file)));
    } catch (final IOException e) {
      log.warn("{} is not cached, its temporary file failed: {}", path, e.getMessage());
      return blob.content();
    }
  }

  private void storeBlob(final RepoInfo repoInfo, final String path, final EncryptedTempFile file) {

    try (file) {
      this.proxyCacheService.store(repoInfo, path, file.openInputStream());
    } catch (final IOException | RuntimeException e) {
      log.warn("Could not cache {} of {}", path, repoInfo.getName(), e);
    }
  }

  private static String manifestPath(final String imageName, final String reference) {
    return BlobDigests.isSupported(reference)
        ? manifestPath(reference)
        : "manifests/" + imageName + "/" + reference;
  }

  private static String manifestPath(final String digest) {
    return "manifests/" + OciDigestUtils.normalize(digest);
  }

  private static RepoInfo repoOf(final ProtocolContext context) {
    return (RepoInfo) ProtocolContextUtils.<UUID>getRepoInfo(context);
  }
}
