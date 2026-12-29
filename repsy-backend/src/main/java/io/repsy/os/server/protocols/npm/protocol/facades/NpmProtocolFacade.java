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
package io.repsy.os.server.protocols.npm.protocol.facades;

import io.repsy.core.error_handling.exceptions.ItemNotFoundException;
import io.repsy.libs.protocol.router.ProtocolContext;
import io.repsy.os.server.protocols.npm.shared.proxy.services.NpmProxyService;
import io.repsy.os.server.protocols.npm.shared.storage.services.NpmStorageService;
import io.repsy.os.shared.repo.dtos.RepoInfo;
import io.repsy.protocols.npm.protocol.facades.AbstractNpmProtocolFacade;
import io.repsy.protocols.npm.shared.constants.NpmConstants;
import io.repsy.protocols.npm.shared.npm_package.services.NpmPackageService;
import io.repsy.protocols.npm.shared.utils.NpmMetadataUtils;
import io.repsy.protocols.npm.shared.utils.NpmPackageUtils;
import io.repsy.protocols.npm.shared.utils.NpmRevPath;
import io.repsy.protocols.shared.utils.ProtocolContextUtils;
import java.io.IOException;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.UUID;
import lombok.SneakyThrows;
import org.jspecify.annotations.Nullable;
import org.springframework.core.io.Resource;
import org.springframework.stereotype.Component;

@Component
public class NpmProtocolFacade extends AbstractNpmProtocolFacade<UUID, UUID> {

  private final NpmStorageService npmStorageService;
  private final NpmProxyService npmProxyService;

  public NpmProtocolFacade(
      final NpmPackageService<UUID, UUID> npmPackageService,
      final NpmStorageService npmStorageService,
      final NpmProxyService npmProxyService) {

    super(npmPackageService, npmStorageService);
    this.npmStorageService = npmStorageService;
    this.npmProxyService = npmProxyService;
  }

  @Override
  public Map<String, Object> getPackageMetadata(
      final ProtocolContext context,
      final @Nullable String scopeName,
      final String packageName,
      final String acceptHeader)
      throws IOException {

    try {
      return super.getPackageMetadata(context, scopeName, packageName, acceptHeader);
    } catch (final ItemNotFoundException e) {
      final var abbreviated = NpmMetadataUtils.isRequestedAbbreviatedMetadata(acceptHeader);
      final var packument =
          this.findPackument(context, scopeName, packageName, abbreviated).orElseThrow(() -> e);

      this.npmStorageService.prepareForServing(packument, repoOf(context).getName());

      // Only the full packument has the times of the versions.
      return abbreviated && packument.containsKey("time")
          ? this.npmStorageService.createAbbreviatedMetadata(packument)
          : packument;
    }
  }

  @Override
  @SneakyThrows
  public boolean packageExists(
      final ProtocolContext context, final @Nullable String scopeName, final String packageName) {

    return super.packageExists(context, scopeName, packageName)
        || this.findPackument(context, scopeName, packageName, true).isPresent();
  }

  @Override
  @SneakyThrows
  public Map<String, String> getMappedDistributionTags(
      final ProtocolContext context, final @Nullable String scopeName, final String packageName) {

    try {
      return super.getMappedDistributionTags(context, scopeName, packageName);
    } catch (final ItemNotFoundException e) {
      final var packument =
          this.findPackument(context, scopeName, packageName, true).orElseThrow(() -> e);

      return tagsOf(packument);
    }
  }

  private static Map<String, String> tagsOf(final Map<String, Object> packument) {

    final var tags = new TreeMap<String, String>();

    if (packument.get(NpmConstants.DIST_TAGS) instanceof final Map<?, ?> upstreamTags) {
      upstreamTags.forEach(
          (tag, version) -> tags.put(String.valueOf(tag), String.valueOf(version)));
    }

    return tags;
  }

  @Override
  public Resource getTarball(
      final ProtocolContext context,
      final @Nullable String scopeName,
      final String packageName,
      final String filename)
      throws IOException {

    try {
      return super.getTarball(context, scopeName, packageName, filename);
    } catch (final ItemNotFoundException e) {
      final var version = versionOf(packageName, filename);

      if (version.isEmpty() || !this.mayAskUpstream(context, scopeName, packageName)) {
        throw e;
      }

      return this.npmProxyService
          .findTarball(
              repoOf(context), NpmPackageUtils.buildFullName(scopeName, packageName), version.get())
          .orElseThrow(() -> e);
    }
  }

  @Override
  @SneakyThrows
  public boolean tarballExists(
      final ProtocolContext context,
      final @Nullable String scopeName,
      final String packageName,
      final String filename) {

    try {
      super.getTarball(context, scopeName, packageName, filename);

      return true;
    } catch (final ItemNotFoundException _) {
      final var version = versionOf(packageName, filename);

      return version.isPresent()
          && this.mayAskUpstream(context, scopeName, packageName)
          && this.npmProxyService.hasTarball(
              repoOf(context),
              NpmPackageUtils.buildFullName(scopeName, packageName),
              version.get());
    }
  }

  /** A client may put the scope before the file name ({@code @scope/name-1.0.0.tgz}). */
  private static Optional<String> versionOf(final String packageName, final String filename) {
    return NpmRevPath.versionOfTarball(
        packageName, filename.substring(filename.lastIndexOf('/') + 1));
  }

  private Optional<Map<String, Object>> findPackument(
      final ProtocolContext context,
      final @Nullable String scopeName,
      final String packageName,
      final boolean abbreviated)
      throws IOException {

    return this.mayAskUpstream(context, scopeName, packageName)
        ? this.npmProxyService.findPackument(
            repoOf(context), NpmPackageUtils.buildFullName(scopeName, packageName), abbreviated)
        : Optional.empty();
  }

  /**
   * A package the repository holds is its own, with every version: an upstream package of the same
   * name is neither mixed with it nor served in its place.
   */
  private boolean mayAskUpstream(
      final ProtocolContext context, final @Nullable String scopeName, final String packageName) {

    return repoOf(context).isProxyEnabled()
        && !super.packageExists(context, scopeName, packageName);
  }

  private static RepoInfo repoOf(final ProtocolContext context) {
    return (RepoInfo) ProtocolContextUtils.<UUID>getRepoInfo(context);
  }
}
