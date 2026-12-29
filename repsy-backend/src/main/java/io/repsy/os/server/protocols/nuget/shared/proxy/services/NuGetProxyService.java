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

import static io.repsy.protocols.nuget.shared.proxy.NuGetUpstreamRegistrationUtils.mayHold;
import static io.repsy.protocols.nuget.shared.proxy.NuGetUpstreamRegistrationUtils.pagesOf;
import static io.repsy.protocols.nuget.shared.proxy.NuGetUpstreamRegistrationUtils.toIndex;
import static io.repsy.protocols.nuget.shared.proxy.NuGetUpstreamRegistrationUtils.toLeaf;
import static io.repsy.protocols.nuget.shared.proxy.NuGetUpstreamRegistrationUtils.toPage;

import io.repsy.libs.proxy.upstream.Upstream;
import io.repsy.libs.proxy.upstream.UpstreamUnavailableException;
import io.repsy.os.server.protocols.shared.proxy.services.ProxyCacheService;
import io.repsy.os.shared.repo.dtos.RepoInfo;
import io.repsy.protocols.nuget.shared.proxy.NuGetPackageFile;
import io.repsy.protocols.nuget.shared.proxy.NuGetUpstreamClient;
import io.repsy.protocols.nuget.shared.proxy.NuGetUpstreamNames;
import io.repsy.protocols.nuget.shared.proxy.NuGetUpstreamPackage;
import io.repsy.protocols.nuget.shared.proxy.NuGetUpstreamVersions;
import io.repsy.protocols.shared.storage.StreamedResource;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;
import lombok.RequiredArgsConstructor;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.Resource;
import org.springframework.stereotype.Service;
import tools.jackson.databind.node.ObjectNode;

/**
 * Answers the packages a NuGet proxy repository does not hold (RPS-2997). Every method throws an
 * {@link UpstreamUnavailableException} when the answer is not cached and an upstream could not be
 * asked.
 */
@Service
@RequiredArgsConstructor
public class NuGetProxyService {

  private static final String PACKAGES = "packages/";
  private static final long UNKNOWN_LENGTH = -1;

  private final NuGetProxyMetadataService metadataService;
  private final ProxyCacheService proxyCacheService;
  private final NuGetUpstreamClient upstreamClient;

  /** The versions of a package, empty when no upstream has it. */
  public Optional<List<String>> findVersions(final RepoInfo repoInfo, final String packageId)
      throws IOException {

    final var id = NuGetUpstreamNames.normalizeId(packageId);

    return id.isEmpty()
        ? Optional.empty()
        : this.metadataService
            .findVersions(repoInfo, id.get())
            .map(NuGetUpstreamVersions::versions);
  }

  /**
   * The {@code .nupkg} from the cache or an upstream. One of an upstream is answered while it
   * arrives, checked on the way, and cached once it is complete.
   */
  public Optional<Resource> findPackage(final RepoInfo repoInfo, final NuGetPackageFile file)
      throws IOException {

    final var cached = this.findCached(repoInfo, file.nupkgPath());

    if (cached.isPresent()) {
      return cached;
    }

    final var upstream = this.findUpstream(repoInfo, file);

    return upstream.isEmpty()
        ? Optional.empty()
        : this.upstreamClient
            .fetchPackage(upstream.get(), this.metadataService.resourcesOf(repoInfo), file)
            .map(found -> this.serve(repoInfo, file, found));
  }

  /**
   * The length of what {@link #findPackage} would find, without a download.
   *
   * @return empty when no upstream has the version, a negative number when its length is not known
   */
  public OptionalLong findPackageLength(final RepoInfo repoInfo, final NuGetPackageFile file)
      throws IOException {

    final var cached = this.findCached(repoInfo, file.nupkgPath());

    if (cached.isPresent()) {
      return OptionalLong.of(cached.get().contentLength());
    }

    return this.findUpstream(repoInfo, file).isPresent()
        ? OptionalLong.of(UNKNOWN_LENGTH)
        : OptionalLong.empty();
  }

  private Resource serve(
      final RepoInfo repoInfo, final NuGetPackageFile file, final NuGetUpstreamPackage found) {

    final var content =
        repoInfo.isCacheEnabled() && found.checked()
            ? this.proxyCacheService.storeWhileRead(
                repoInfo, PACKAGES + file.nupkgPath(), found.content())
            : found.content();

    return StreamedResource.of(content, found.length());
  }

  /** The {@code .nuspec} from the cache or an upstream. */
  public Optional<Resource> findNuspec(final RepoInfo repoInfo, final NuGetPackageFile file)
      throws IOException {

    final var cached = this.findCached(repoInfo, file.nuspecPath());

    if (cached.isPresent()) {
      return cached;
    }

    final var upstream = this.findUpstream(repoInfo, file);

    if (upstream.isEmpty()) {
      return Optional.empty();
    }

    final var nuspec =
        this.upstreamClient.fetchNuspec(
            upstream.get(), this.metadataService.resourcesOf(repoInfo), file);

    if (repoInfo.isCacheEnabled()) {
      nuspec.ifPresent(
          content ->
              this.proxyCacheService.store(
                  repoInfo, PACKAGES + file.nuspecPath(), new ByteArrayInputStream(content)));
    }

    return nuspec.map(ByteArrayResource::new);
  }

  private Optional<Resource> findCached(final RepoInfo repoInfo, final String path) {

    return repoInfo.isCacheEnabled()
        ? this.proxyCacheService.find(repoInfo, PACKAGES + path)
        : Optional.empty();
  }

  /**
   * The upstream that has a version: the one its package comes from. A version the cached list
   * lacks may be newer than it, so the list is asked for again.
   */
  private Optional<Upstream> findUpstream(final RepoInfo repoInfo, final NuGetPackageFile file)
      throws IOException {

    final var known = this.metadataService.findVersions(repoInfo, file.packageId());
    final var versions =
        known.isEmpty() || hasVersion(known.get(), file) || !repoInfo.isCacheEnabled()
            ? known
            : this.metadataService.refreshVersions(repoInfo, file.packageId());

    return versions
        .filter(found -> hasVersion(found, file))
        .flatMap(found -> this.metadataService.findUpstream(repoInfo, found));
  }

  private static boolean hasVersion(
      final NuGetUpstreamVersions versions, final NuGetPackageFile file) {
    return versions.versions().contains(file.version());
  }

  /** The registration index, with the links of this repository. */
  public Optional<ObjectNode> findRegistrationIndex(
      final RepoInfo repoInfo, final String packageId, final String baseUrl) throws IOException {

    final var found = this.findRegistration(repoInfo, packageId);

    return found.map(registration -> toIndex(registration.index(), registration.id(), baseUrl));
  }

  /** A page of the registration index, with the links of this repository. */
  public Optional<ObjectNode> findRegistrationPage(
      final RepoInfo repoInfo, final String packageId, final int number, final String baseUrl)
      throws IOException {

    final var found = this.findRegistration(repoInfo, packageId);

    if (found.isEmpty()
        || !(pagesOf(found.get().index()).path(number) instanceof final ObjectNode page)) {
      return Optional.empty();
    }

    return this.readPage(repoInfo, found.get(), page)
        .map(read -> toPage(read, number, found.get().id(), baseUrl));
  }

  /** The registration leaf of a version, with the links of this repository. */
  public Optional<ObjectNode> findRegistrationLeaf(
      final RepoInfo repoInfo, final NuGetPackageFile file, final String baseUrl)
      throws IOException {

    final var known = this.findRegistration(repoInfo, file.packageId());

    if (known.isEmpty()) {
      return Optional.empty();
    }

    final var leaf = this.findLeaf(repoInfo, known.get(), file, baseUrl);

    return leaf.isPresent() || !repoInfo.isCacheEnabled()
        ? leaf
        : this.findNewLeaf(repoInfo, known.get().upstream(), file, baseUrl);
  }

  /** A version the cached index lacks may be newer than it. */
  private Optional<ObjectNode> findNewLeaf(
      final RepoInfo repoInfo,
      final Upstream upstream,
      final NuGetPackageFile file,
      final String baseUrl)
      throws IOException {

    final var index =
        this.metadataService.refreshRegistrationIndex(repoInfo, upstream, file.packageId());

    return index.isEmpty()
        ? Optional.empty()
        : this.findLeaf(
            repoInfo, new Registration(upstream, file.packageId(), index.get()), file, baseUrl);
  }

  private Optional<ObjectNode> findLeaf(
      final RepoInfo repoInfo,
      final Registration registration,
      final NuGetPackageFile file,
      final String baseUrl)
      throws IOException {

    for (final var candidate : pagesOf(registration.index())) {
      if (candidate instanceof final ObjectNode page && mayHold(page, file.version())) {
        final var leaf =
            this.readPage(repoInfo, registration, page)
                .flatMap(read -> toLeaf(read, file, baseUrl));

        if (leaf.isPresent()) {
          return leaf;
        }
      }
    }

    return Optional.empty();
  }

  private Optional<ObjectNode> readPage(
      final RepoInfo repoInfo, final Registration registration, final ObjectNode page)
      throws IOException {

    return this.metadataService.findRegistrationPage(
        repoInfo, registration.upstream(), registration.id(), page);
  }

  private Optional<Registration> findRegistration(final RepoInfo repoInfo, final String packageId)
      throws IOException {

    final var id = NuGetUpstreamNames.normalizeId(packageId);

    if (id.isEmpty()) {
      return Optional.empty();
    }

    final var upstream =
        this.metadataService
            .findVersions(repoInfo, id.get())
            .flatMap(versions -> this.metadataService.findUpstream(repoInfo, versions));

    return upstream.isEmpty()
        ? Optional.empty()
        : this.metadataService
            .findRegistrationIndex(repoInfo, upstream.get(), id.get())
            .map(index -> new Registration(upstream.get(), id.get(), index));
  }

  /**
   * The registration of a package.
   *
   * @param upstream The one the package comes from
   * @param id The id in lower case
   * @param index The index as the upstream wrote it
   */
  private record Registration(Upstream upstream, String id, ObjectNode index) {}
}
