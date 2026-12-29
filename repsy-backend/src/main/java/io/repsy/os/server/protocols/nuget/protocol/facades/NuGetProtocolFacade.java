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
package io.repsy.os.server.protocols.nuget.protocol.facades;

import static io.repsy.protocols.nuget.shared.utils.NuGetPackageUtils.extractPackageId;
import static io.repsy.protocols.nuget.shared.utils.NuGetPackageUtils.extractPackageIdAndVersion;

import io.repsy.core.error_handling.exceptions.ItemNotFoundException;
import io.repsy.libs.protocol.router.ProtocolContext;
import io.repsy.os.server.protocols.nuget.shared.proxy.services.NuGetProxyService;
import io.repsy.os.shared.repo.dtos.RepoInfo;
import io.repsy.protocols.nuget.protocol.facades.AbstractNuGetProtocolFacade;
import io.repsy.protocols.nuget.shared.packages.services.NuGetPackageService;
import io.repsy.protocols.nuget.shared.proxy.NuGetPackageFile;
import io.repsy.protocols.nuget.shared.storage.services.NuGetStorageService;
import io.repsy.protocols.shared.utils.ProtocolContextUtils;
import java.io.IOException;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import lombok.SneakyThrows;
import org.springframework.core.io.Resource;
import org.springframework.stereotype.Component;
import tools.jackson.databind.node.ObjectNode;

/** Asks the upstreams of a proxy repository for a package it does not hold (RPS-2997). */
@Component
public class NuGetProtocolFacade extends AbstractNuGetProtocolFacade<UUID> {

  private static final String PACKAGE_ROUTE = "/v3/package/";
  private static final String JSON_EXTENSION = ".json";

  private final NuGetPackageService<UUID> packageService;
  private final NuGetProxyService proxyService;

  public NuGetProtocolFacade(
      final NuGetStorageService nuGetStorageService,
      final NuGetPackageService<UUID> nuGetPackageService,
      final NuGetProxyService nuGetProxyService) {

    super(nuGetStorageService, nuGetPackageService);
    this.packageService = nuGetPackageService;
    this.proxyService = nuGetProxyService;
  }

  @Override
  @SneakyThrows
  public List<String> getPackageVersions(final ProtocolContext context) {

    try {
      return super.getPackageVersions(context);
    } catch (final ItemNotFoundException e) {
      if (!this.mayAskUpstream(context)) {
        throw e;
      }

      return this.proxyService
          .findVersions(repoOf(context), extractPackageId(context))
          .orElseThrow(() -> e);
    }
  }

  @Override
  @SneakyThrows
  public Resource downloadNuPackage(final ProtocolContext context) {

    try {
      return super.downloadNuPackage(context);
    } catch (final ItemNotFoundException e) {
      return this.proxyService
          .findPackage(repoOf(context), this.upstreamFileOf(context, e))
          .orElseThrow(() -> e);
    }
  }

  @Override
  public long getNuPackageLength(final ProtocolContext context) throws IOException {

    try {
      return super.getNuPackageLength(context);
    } catch (final ItemNotFoundException e) {
      return this.proxyService
          .findPackageLength(repoOf(context), this.upstreamFileOf(context, e))
          .orElseThrow(() -> e);
    }
  }

  @Override
  @SneakyThrows
  public Resource downloadNuspec(final ProtocolContext context) {

    try {
      return super.downloadNuspec(context);
    } catch (final ItemNotFoundException e) {
      return this.proxyService
          .findNuspec(repoOf(context), this.upstreamFileOf(context, e))
          .orElseThrow(() -> e);
    }
  }

  @Override
  public Optional<ObjectNode> findUpstreamRegistrationIndex(
      final ProtocolContext context, final String baseUrl) throws IOException {

    return this.mayAskUpstream(context)
        ? this.proxyService.findRegistrationIndex(
            repoOf(context), extractPackageId(context), baseUrl)
        : Optional.empty();
  }

  @Override
  public Optional<ObjectNode> findUpstreamRegistrationPage(
      final ProtocolContext context, final int number, final String baseUrl) throws IOException {

    return this.mayAskUpstream(context)
        ? this.proxyService.findRegistrationPage(
            repoOf(context), extractPackageId(context), number, baseUrl)
        : Optional.empty();
  }

  @Override
  public Optional<ObjectNode> findUpstreamRegistrationLeaf(
      final ProtocolContext context, final String baseUrl) throws IOException {

    final var leaf = extractPackageIdAndVersion(context);
    final var version =
        leaf.version().substring(0, leaf.version().length() - JSON_EXTENSION.length());
    final var file = NuGetPackageFile.of(leaf.id(), version);

    return file.isPresent() && this.mayAskUpstream(context)
        ? this.proxyService.findRegistrationLeaf(repoOf(context), file.get(), baseUrl)
        : Optional.empty();
  }

  /** The requested file, or the failure of the repository when no upstream is asked for it. */
  private NuGetPackageFile upstreamFileOf(
      final ProtocolContext context, final ItemNotFoundException notFound) {

    final var path = ProtocolContextUtils.getRelativePath(context).getPath();
    final var file = NuGetPackageFile.parse(path.substring(PACKAGE_ROUTE.length()));

    if (file.isEmpty() || !this.mayAskUpstream(context)) {
      throw notFound;
    }

    return file.get();
  }

  /**
   * A package the repository holds is its own, with every version: an upstream package of the same
   * id is neither mixed with it nor served in its place.
   */
  private boolean mayAskUpstream(final ProtocolContext context) {

    final var repoInfo = repoOf(context);

    return repoInfo.isProxyEnabled()
        && !this.packageService.packageExists(repoInfo, extractPackageId(context));
  }

  private static RepoInfo repoOf(final ProtocolContext context) {
    return (RepoInfo) ProtocolContextUtils.<UUID>getRepoInfo(context);
  }
}
