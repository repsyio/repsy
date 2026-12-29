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
package io.repsy.protocols.pypi.protocol.facades;

import static io.repsy.protocols.pypi.shared.utils.PypiPackageUtils.parseUploadForm;

import freemarker.template.TemplateException;
import io.repsy.core.error_handling.exceptions.AccessNotAllowedException;
import io.repsy.core.error_handling.exceptions.BadRequestException;
import io.repsy.libs.protocol.router.ProtocolContext;
import io.repsy.libs.storage.core.dtos.BaseUsages;
import io.repsy.protocols.pypi.shared.python_package.dtos.PackageUploadForm;
import io.repsy.protocols.pypi.shared.python_package.services.PypiPackageService;
import io.repsy.protocols.pypi.shared.storage.services.PypiStorageService;
import io.repsy.protocols.pypi.shared.utils.PackageStorageUtils;
import io.repsy.protocols.pypi.shared.utils.PypiPackageUtils;
import io.repsy.protocols.pypi.shared.utils.PypiPublishLimits;
import io.repsy.protocols.pypi.shared.utils.ReleaseVersion;
import io.repsy.protocols.shared.constants.ProtocolErrorCodes;
import io.repsy.protocols.shared.repo.dtos.BaseRepoInfo;
import io.repsy.protocols.shared.storage.RepoRef;
import io.repsy.protocols.shared.utils.ProtocolContextUtils;
import io.repsy.protocols.shared.utils.StoredUpload;
import io.repsy.protocols.shared.utils.VersionPolicyUtils;
import java.io.IOException;
import java.nio.file.Paths;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.event.Level;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.Resource;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.util.HtmlUtils;

/**
 * Base of the backend implementation of {@link PypiProtocolFacade}.
 *
 * @param <R> the type of the repo id
 * @param <P> the type of the package id, which can differ from the repo id's
 */
@Slf4j
@RequiredArgsConstructor
public abstract class AbstractPypiProtocolFacade<R, P> implements PypiProtocolFacade<R> {

  private static final String ARTIFACT_NAME = "artifactName";
  private static final String ARTIFACT_VERSION = "artifactVersion";
  private static final String STORAGE_PATH = "storagePath";

  private final PypiStorageService<R> pypiStorageService;
  private final PypiPackageService<R, P> pypiPackageService;

  @Override
  public void uploadPackage(
      final ProtocolContext context,
      final Map<String, Object> parameterMap,
      final MultipartFile file)
      throws IOException {

    // An archive has at least one byte: an empty file part would otherwise be stored as a zero-byte
    // wheel whose sha256 the client computed of nothing (RPS-1466).
    if (file.isEmpty()) {
      throw new BadRequestException(ProtocolErrorCodes.PYPI_ARCHIVE_EMPTY);
    }

    final var repoInfo = ProtocolContextUtils.<R>getRepoInfo(context);

    final var uploadForm = parseUploadForm(parameterMap);
    uploadForm.setNormalizedName(PypiPackageUtils.normalizePackageName(uploadForm.getName()));

    // Guard every length-limited value before anything is written (RPS-1137): a publish this
    // refuses leaves no orphan archive, and one it lets through never fails the row insert.
    PypiPublishLimits.checkPackageName(uploadForm.getName());
    PypiPublishLimits.checkVersion(uploadForm.getVersion());
    PypiPublishLimits.checkRequiresPython(uploadForm.getRequiresPython());
    PypiPublishLimits.dropOverLongFields(uploadForm);

    PackageStorageUtils.checkArchiveFilename(file);
    // The file must belong to the release it is published under: the local segment of a version
    // (1.0+cu118) is part of the release, so it cannot differ between the two (RPS-1662).
    PackageStorageUtils.checkArchiveVersion(file, uploadForm.getVersion());
    PackageStorageUtils.checkSha256Digest(uploadForm);

    final var actualDigest = PackageStorageUtils.computeSha256(file);
    if (!actualDigest.equalsIgnoreCase(uploadForm.getSha256Digest())) {
      throw new BadRequestException(ProtocolErrorCodes.SHA256_DIGEST_MISMATCH);
    }
    uploadForm.setSha256Digest(actualDigest);

    this.checkOverridePermission(repoInfo, uploadForm, file);
    this.checkVersionPolicy(repoInfo, uploadForm);

    final var packageUsage = this.savePackage(repoInfo, uploadForm, file);

    context.addProperty(ARTIFACT_NAME, uploadForm.getNormalizedName());
    context.addProperty(ARTIFACT_VERSION, ReleaseVersion.of(uploadForm.getVersion()).getVersion());
    context.addProperty(
        STORAGE_PATH,
        Paths.get(uploadForm.getNormalizedName(), file.getOriginalFilename()).toString());
    ProtocolContextUtils.addUsages(context, packageUsage);
  }

  @Override
  public Resource downloadArchiveFile(
      final ProtocolContext context, final String packageName, final String fileName)
      throws IOException {

    final var repoInfo = ProtocolContextUtils.getRepoInfo(context);

    return this.pypiStorageService.getArchiveFile(RepoRef.of(repoInfo), packageName, fileName);
  }

  @Override
  public long getArchiveFileLength(
      final ProtocolContext context, final String packageName, final String fileName)
      throws IOException {

    return this.downloadArchiveFile(context, packageName, fileName).contentLength();
  }

  @Override
  public ByteArrayResource getPackageList(
      final ProtocolContext context, final String packageNormalizedName)
      throws IOException, TemplateException {

    final var repoInfo = ProtocolContextUtils.<R>getRepoInfo(context);

    return this.fetchFromLocalStorage(repoInfo, packageNormalizedName);
  }

  @Override
  public ByteArrayResource fetchFromLocalStorage(
      final BaseRepoInfo<R> repoInfo, final String packageNormalizedName)
      throws TemplateException, IOException {

    final var packageInfo =
        this.pypiPackageService.getPackage(repoInfo.getId(), packageNormalizedName);

    // PEP 503: data-requires-python is omitted when a release has none, so a null value
    // (legacy rows, other writers) is left out of the map instead of failing the index.
    final var requiresPythonMap = new HashMap<String, String>();

    for (final var release :
        this.pypiPackageService.getReleaseIndexListItemInfos(packageInfo.getId())) {
      final var version = release.getVersion();
      final var requiresPython = release.getRequiresPython();

      if (requiresPython != null) {
        requiresPythonMap.put(version, HtmlUtils.htmlEscape(requiresPython));
      }
    }

    return this.pypiStorageService.getPackageArchiveFileList(
        repoInfo, packageNormalizedName, requiresPythonMap);
  }

  /**
   * Refuses a new release whose version the repo's version policy does not accept (RPS-2785). A
   * further file of a release the package already has (another wheel) is a change to an existing
   * release and is not checked. The version is judged as declared, before normalisation.
   */
  private void checkVersionPolicy(
      final BaseRepoInfo<R> repoInfo, final PackageUploadForm uploadForm) {

    if (!VersionPolicyUtils.isEnforced(repoInfo)
        || this.isExistingRelease(
            repoInfo, uploadForm.getNormalizedName(), uploadForm.getVersion())) {
      return;
    }

    VersionPolicyUtils.checkUploadVersion(repoInfo, uploadForm.getVersion());
  }

  private boolean isExistingRelease(
      final BaseRepoInfo<R> repoInfo, final String normalizedName, final String version) {

    if (!this.pypiPackageService.packageExists(repoInfo.getId(), normalizedName)) {
      return false;
    }

    final var releaseVersion = ReleaseVersion.of(version).getVersion();
    final var packageInfo = this.pypiPackageService.getPackage(repoInfo.getId(), normalizedName);

    return this.pypiPackageService.getReleaseIndexListItemInfos(packageInfo.getId()).stream()
        .anyMatch(release -> releaseVersion.equals(release.getVersion()));
  }

  @Override
  public boolean packageExists(final ProtocolContext context, final String packageNormalizedName) {

    final var repoInfo = ProtocolContextUtils.<R>getRepoInfo(context);

    return this.pypiPackageService.packageExists(repoInfo.getId(), packageNormalizedName);
  }

  @Override
  public boolean archiveFileExists(
      final ProtocolContext context, final String packageName, final String fileName) {

    final var repoInfo = ProtocolContextUtils.<R>getRepoInfo(context);

    return this.pypiStorageService.isPackageFileExist(
        repoInfo.getStorageKey(), packageName, fileName);
  }

  private void checkOverridePermission(
      final BaseRepoInfo<R> repoInfo,
      final PackageUploadForm uploadForm,
      final MultipartFile file) {

    if (repoInfo.isAllowOverride()) {
      return;
    }

    if (this.archiveExists(repoInfo, uploadForm, file)) {
      throw new AccessNotAllowedException(ProtocolErrorCodes.FILE_ALREADY_EXISTS);
    }
  }

  private boolean archiveExists(
      final BaseRepoInfo<R> repoInfo,
      final PackageUploadForm uploadForm,
      final MultipartFile file) {

    return this.pypiStorageService.isPackageFileExist(
        repoInfo.getStorageKey(),
        uploadForm.getNormalizedName(),
        Objects.requireNonNull(file.getOriginalFilename()));
  }

  private BaseUsages savePackage(
      final BaseRepoInfo<R> repoInfo, final PackageUploadForm uploadForm, final MultipartFile file)
      throws IOException {

    return this.pypiPackageService.publishRelease(
        repoInfo, uploadForm, () -> this.storeArchive(repoInfo, uploadForm, file));
  }

  /**
   * Stores the archive while {@link PypiPackageService#publishRelease} still holds the package's
   * row lock. A failure rolls the rows back, and for a file that was not there before the partly
   * written files are removed. A file being replaced keeps its row and is left alone.
   */
  private BaseUsages storeArchive(
      final BaseRepoInfo<R> repoInfo, final PackageUploadForm uploadForm, final MultipartFile file)
      throws IOException {

    // The check before the transaction cannot see a concurrent upload of the same file. Every
    // upload of the package waits for the one before it, so this one can.
    final var replacesExisting = this.archiveExists(repoInfo, uploadForm, file);

    if (replacesExisting && !repoInfo.isAllowOverride()) {
      throw new AccessNotAllowedException(ProtocolErrorCodes.FILE_ALREADY_EXISTS);
    }

    return StoredUpload.storeOrDiscard(
        () -> this.pypiStorageService.writePackageArchive(RepoRef.of(repoInfo), uploadForm, file),
        () ->
            this.pypiStorageService.discardArchive(
                RepoRef.of(repoInfo),
                uploadForm.getNormalizedName(),
                Objects.requireNonNull(file.getOriginalFilename())),
        replacesExisting,
        log,
        Level.WARN,
        "archive " + file.getOriginalFilename() + " of package " + uploadForm.getNormalizedName());
  }
}
