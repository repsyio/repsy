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
package io.repsy.protocols.nuget.protocol.facades;

import static io.repsy.protocols.nuget.shared.mappers.NuGetResponseMapper.toLeafItem;
import static io.repsy.protocols.nuget.shared.utils.NuGetPackageUtils.checkVersionAllowance;
import static io.repsy.protocols.nuget.shared.utils.NuGetPackageUtils.copyStreamToFile;
import static io.repsy.protocols.nuget.shared.utils.NuGetPackageUtils.extractPackageId;
import static io.repsy.protocols.nuget.shared.utils.NuGetPackageUtils.extractPackageIdAndVersion;
import static io.repsy.protocols.nuget.shared.utils.NuGetRegistrationPageUtils.FORMAT_JSON;
import static io.repsy.protocols.nuget.shared.utils.NuGetRegistrationPageUtils.NUGET_CONTEXT;
import static io.repsy.protocols.nuget.shared.utils.NuGetRegistrationPageUtils.buildRegistrationPages;
import static io.repsy.protocols.nuget.shared.utils.NuGetServiceIndexResources.build;
import static io.repsy.protocols.nuget.shared.utils.NuGetVersionUtils.isSemVer2;
import static io.repsy.protocols.nuget.shared.utils.NuGetVersionUtils.normalizeNuGetVersion;
import static io.repsy.protocols.nuget.shared.utils.NuspecUtils.readNuspecMetadata;

import io.repsy.libs.protocol.router.ProtocolContext;
import io.repsy.libs.storage.core.dtos.BaseUsages;
import io.repsy.protocols.nuget.protocol.facades.contracts.NuGetProtocolFacade;
import io.repsy.protocols.nuget.protocol.facades.dtos.NuspecMetadata;
import io.repsy.protocols.nuget.shared.dtos.NuGetAutocompleteResponse;
import io.repsy.protocols.nuget.shared.dtos.NuGetRegistrationIndexResponse;
import io.repsy.protocols.nuget.shared.dtos.NuGetRegistrationLeafResponse;
import io.repsy.protocols.nuget.shared.dtos.NuGetSearchResponse;
import io.repsy.protocols.nuget.shared.dtos.NuGetServiceIndexResponse;
import io.repsy.protocols.nuget.shared.mappers.NuGetResponseMapper;
import io.repsy.protocols.nuget.shared.packages.services.NuGetPackageService;
import io.repsy.protocols.nuget.shared.storage.services.NuGetStorageService;
import io.repsy.protocols.nuget.shared.utils.NuGetUrlBuilder;
import io.repsy.protocols.shared.constants.ProtocolAuditActions;
import io.repsy.protocols.shared.dtos.ProtocolAuditEvent;
import io.repsy.protocols.shared.repo.dtos.BaseRepoInfo;
import io.repsy.protocols.shared.storage.RepoRef;
import io.repsy.protocols.shared.utils.ProtocolAuditUtils;
import io.repsy.protocols.shared.utils.ProtocolContextUtils;
import io.repsy.protocols.shared.utils.StoredUpload;
import io.repsy.protocols.shared.utils.VersionPolicyUtils;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

@Slf4j
@RequiredArgsConstructor
public abstract class AbstractNuGetProtocolFacade<I> implements NuGetProtocolFacade {

  private final NuGetStorageService storageService;
  private final NuGetPackageService<I> packageService;

  public static final String USAGES = "usages";
  public static final String SUPPORTED_VERSION = "3.0.0";
  private static final String ARTIFACT_NAME = "artifactName";
  private static final String ARTIFACT_VERSION = "artifactVersion";
  private static final String STORAGE_PATH = "storagePath";
  private static final List<String> REGISTRATION_INDEX_TYPES =
      List.of("catalog:CatalogRoot", "PackageRegistration", "catalog:Permalink");

  /**
   * Records the version and stores its files, in that order and as one unit: see {@link
   * NuGetPackageService#publishVersion}.
   */
  protected BaseUsages doPublish(
      final BaseRepoInfo<I> repoInfo, final NuspecMetadata metadata, final Path tempFile)
      throws IOException {

    return this.packageService.publishVersion(
        repoInfo,
        metadata.packageId(),
        metadata.version(),
        metadata.nuspecXml(),
        metadata.readme(),
        replacesExisting -> this.storePackage(repoInfo, metadata, tempFile, replacesExisting));
  }

  @Override
  public NuGetServiceIndexResponse getServiceIndex(
      final ProtocolContext context, final String baseUrl) {

    return new NuGetServiceIndexResponse(NUGET_CONTEXT, SUPPORTED_VERSION, build(baseUrl));
  }

  @Override
  public void publish(final ProtocolContext context, final InputStream pureZipStream)
      throws IOException {

    final Path tempFile = Files.createTempFile("nuget-", ".nupkg");

    try {
      copyStreamToFile(pureZipStream, tempFile);

      final var metadata = readNuspecMetadata(tempFile);
      final var repoInfo = ProtocolContextUtils.<I>getRepoInfo(context);

      checkVersionAllowance(metadata.version(), repoInfo);

      // A new version must follow the repo's version policy (RPS-2785); a re-upload changes an
      // existing one and is judged by the override setting below.
      if (VersionPolicyUtils.isEnforced(repoInfo)
          && !this.packageService.versionExists(
              repoInfo, metadata.packageId(), metadata.version())) {
        VersionPolicyUtils.checkUploadVersion(repoInfo, metadata.version());
      }

      if (!repoInfo.isAllowOverride()
          && this.packageService.versionExists(
              repoInfo, metadata.packageId(), metadata.version())) {
        throw new ResponseStatusException(
            HttpStatus.CONFLICT,
            "Version "
                + metadata.version()
                + " of package "
                + metadata.packageId()
                + " already exists.");
      }

      final var usages = this.doPublish(repoInfo, metadata, tempFile);

      log.info(
          "Successfully published and stored NuGet package {} {}",
          metadata.packageId(),
          metadata.version());

      final var normalizedId = metadata.packageId().toLowerCase(Locale.ROOT);
      final var normalizedVersion = normalizeNuGetVersion(metadata.version());

      context.addProperty(ARTIFACT_NAME, metadata.packageId());
      context.addProperty(ARTIFACT_VERSION, metadata.version());
      context.addProperty(
          STORAGE_PATH,
          String.format(
              "packages/%s/%s/%s.%s.nupkg",
              normalizedId, normalizedVersion, normalizedId, normalizedVersion));
      context.addProperty(USAGES, usages);
    } finally {
      Files.deleteIfExists(tempFile);
    }
  }

  @Override
  public List<String> getPackageVersions(final ProtocolContext context) {

    final var repoInfo = ProtocolContextUtils.<I>getRepoInfo(context);
    final var packageId = extractPackageId(context);

    return this.packageService.getAllVersionInfos(repoInfo, packageId).stream()
        .map(v -> v.version().toLowerCase(Locale.ROOT))
        .toList();
  }

  @Override
  public Resource downloadNuPackage(final ProtocolContext context) {

    final var repoInfo = ProtocolContextUtils.<I>getRepoInfo(context);
    final var packageId = extractPackageId(context);
    final var packageIdVersion = extractPackageIdAndVersion(context);
    final var resource = this.getNuPackage(context);

    try {
      this.packageService.incrementDownloadCount(repoInfo, packageId, packageIdVersion.version());
    } catch (final Exception e) {
      log.debug(
          "Failed to increment download count for {} {}: {}",
          packageId,
          packageIdVersion.version(),
          e.getMessage());
    }

    return resource;
  }

  @Override
  public Resource getNuPackage(final ProtocolContext context) {

    final var repoInfo = ProtocolContextUtils.<I>getRepoInfo(context);
    final var packageIdVersion = extractPackageIdAndVersion(context);

    return this.storageService.getNuPkg(
        RepoRef.of(repoInfo), packageIdVersion.id(), packageIdVersion.version());
  }

  @Override
  public void unlistVersion(final ProtocolContext context) {

    final var repoInfo = ProtocolContextUtils.<I>getRepoInfo(context);
    final var packageIdVersion = extractPackageIdAndVersion(context);

    this.packageService.unlistVersion(repoInfo, packageIdVersion.id(), packageIdVersion.version());

    ProtocolAuditUtils.add(
        context,
        ProtocolAuditEvent.onVersion(
            ProtocolAuditActions.PACKAGE_VERSION_UNLIST,
            packageIdVersion.id(),
            packageIdVersion.version()));
  }

  @Override
  public void relistVersion(final ProtocolContext context) {

    final var repoInfo = ProtocolContextUtils.<I>getRepoInfo(context);
    final var packageIdVersion = extractPackageIdAndVersion(context);

    this.packageService.relistVersion(repoInfo, packageIdVersion.id(), packageIdVersion.version());

    ProtocolAuditUtils.add(
        context,
        ProtocolAuditEvent.onVersion(
            ProtocolAuditActions.PACKAGE_VERSION_RELIST,
            packageIdVersion.id(),
            packageIdVersion.version()));
  }

  @Override
  public Resource downloadNuspec(final ProtocolContext context) {

    final var repoInfo = ProtocolContextUtils.<I>getRepoInfo(context);
    final var packageIdVersion = extractPackageIdAndVersion(context);

    return this.storageService.getNuspec(
        RepoRef.of(repoInfo), packageIdVersion.id(), packageIdVersion.version());
  }

  @Override
  public NuGetSearchResponse search(
      final ProtocolContext context,
      final String q,
      final int skip,
      final int take,
      final boolean prerelease,
      final boolean semVer2,
      final String baseUrl) {

    final var repoInfo = ProtocolContextUtils.<I>getRepoInfo(context);
    final var page = this.packageService.search(repoInfo, q, skip, take, prerelease, semVer2);

    final var data =
        page.getContent().stream()
            .map(result -> NuGetResponseMapper.toSearchData(result, baseUrl))
            .toList();

    return new NuGetSearchResponse((int) page.getTotalElements(), data);
  }

  @Override
  public NuGetAutocompleteResponse autocomplete(
      final ProtocolContext context,
      final String q,
      final @Nullable String id,
      final int skip,
      final int take,
      final boolean prerelease,
      final boolean semVer2) {

    final var repoInfo = ProtocolContextUtils.<I>getRepoInfo(context);

    if (id != null && !id.isBlank()) {
      final var versions =
          this.packageService.getVersions(repoInfo, id).stream()
              .filter(v -> prerelease || !v.contains("-"))
              .filter(v -> semVer2 || !isSemVer2(v))
              .toList();
      return new NuGetAutocompleteResponse(versions.size(), versions);
    }

    final var results =
        this.packageService.autocomplete(repoInfo, q, skip, take, prerelease, semVer2);
    return new NuGetAutocompleteResponse(results.size(), results);
  }

  @Override
  public NuGetRegistrationIndexResponse getRegistrationIndex(
      final ProtocolContext context, final String baseUrl) {

    final var repoInfo = ProtocolContextUtils.<I>getRepoInfo(context);
    final var packageId = extractPackageId(context);
    final var idLower = packageId.toLowerCase(Locale.ROOT);
    final var registrationBase = NuGetUrlBuilder.registrationBase(baseUrl, idLower);
    final var indexUrl = NuGetUrlBuilder.leafUrl(registrationBase, "index");

    final var versionInfos = this.packageService.getAllVersionInfos(repoInfo, packageId);

    if (versionInfos.isEmpty()) {
      return new NuGetRegistrationIndexResponse(
          NUGET_CONTEXT, indexUrl, REGISTRATION_INDEX_TYPES, 0, List.of());
    }

    final var packageBase = NuGetUrlBuilder.packageBase(baseUrl, idLower);

    final var leafItems =
        versionInfos.stream()
            .map(v -> toLeafItem(v, registrationBase, packageBase, packageId))
            .toList();

    final var pages = buildRegistrationPages(leafItems, indexUrl);

    return new NuGetRegistrationIndexResponse(
        NUGET_CONTEXT, indexUrl, REGISTRATION_INDEX_TYPES, pages.size(), pages);
  }

  @Override
  public NuGetRegistrationLeafResponse getRegistrationLeaf(
      final ProtocolContext context, final String baseUrl) {

    final var repoInfo = ProtocolContextUtils.<I>getRepoInfo(context);
    final var packageIdVersion = extractPackageIdAndVersion(context);
    final var packageId = packageIdVersion.id();
    final var rawVersion = packageIdVersion.version();
    final var version = this.normalizeVersion(rawVersion);

    final var versionInfo =
        this.packageService
            .findVersionInfo(repoInfo, packageId, version)
            .orElseThrow(
                () ->
                    new IllegalArgumentException(
                        "Version " + version + " not found for package " + packageId));

    final var idLower = packageId.toLowerCase(Locale.ROOT);
    final var registrationBase = NuGetUrlBuilder.registrationBase(baseUrl, idLower);
    final var packageBase = NuGetUrlBuilder.packageBase(baseUrl, idLower);

    return NuGetResponseMapper.toLeafResponse(
        versionInfo, registrationBase, packageBase, packageId);
  }

  private String normalizeVersion(final String rawVersion) {

    return rawVersion.endsWith(FORMAT_JSON)
        ? rawVersion.substring(0, rawVersion.length() - FORMAT_JSON.length())
        : rawVersion;
  }

  private BaseUsages storePackage(
      final BaseRepoInfo<I> repoInfo,
      final NuspecMetadata metadata,
      final Path tempFile,
      final boolean replacesExisting)
      throws IOException {

    final var nuspecBytes = metadata.nuspecXml().getBytes(StandardCharsets.UTF_8);

    // The row is rolled back with a failure, so a half-written new version would be orphaned
    // files. A version being replaced keeps its row, so its files are left alone.
    return StoredUpload.storeOrDiscard(
        () -> {
          try (final var nuPkgStream = Files.newInputStream(tempFile)) {
            return this.storageService.writePackage(
                RepoRef.of(repoInfo),
                metadata.packageId(),
                metadata.version(),
                nuPkgStream,
                nuspecBytes);
          }
        },
        () ->
            this.storageService.deletePackageVersion(
                RepoRef.of(repoInfo), metadata.packageId(), metadata.version()),
        replacesExisting,
        log,
        "NuGet package " + metadata.packageId() + " " + metadata.version());
  }
}
