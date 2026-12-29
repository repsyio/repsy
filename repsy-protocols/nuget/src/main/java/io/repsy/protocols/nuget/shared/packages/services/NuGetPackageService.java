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
package io.repsy.protocols.nuget.shared.packages.services;

import io.repsy.core.error_handling.exceptions.ItemNotFoundException;
import io.repsy.libs.storage.core.dtos.BaseUsages;
import io.repsy.protocols.nuget.shared.packages.dtos.NuGetPackageSearchResult;
import io.repsy.protocols.nuget.shared.packages.dtos.NuGetVersionInfo;
import io.repsy.protocols.shared.repo.dtos.BaseRepoInfo;
import java.io.IOException;
import java.util.List;
import java.util.Optional;
import org.jspecify.annotations.Nullable;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;

public interface NuGetPackageService<I> {

  /**
   * Records the version and, while that write is still open, stores its files through {@code
   * filesWriter}.
   *
   * <p>The row is written first (and flushed, so a unique-index conflict surfaces here) and the
   * files second, inside one transaction. If the row cannot be written, the files are never
   * touched, so a publish that loses a race for a version cannot replace the winner's files. If the
   * files cannot be written, the row is rolled back.
   *
   * <p>The package row of a package's first version is created in that same transaction, so a first
   * push that fails leaves no package without versions behind.
   *
   * @return the usages reported by {@code filesWriter}
   */
  BaseUsages publishVersion(
      BaseRepoInfo<I> repoInfo,
      String packageId,
      String version,
      String nuspecXml,
      @Nullable String readme,
      PackageFilesWriter filesWriter)
      throws IOException;

  boolean versionExists(BaseRepoInfo<I> repoInfo, String packageId, String version);

  void incrementDownloadCount(BaseRepoInfo<I> repoInfo, String packageId, String version);

  void unlistVersion(BaseRepoInfo<I> repoInfo, String packageId, String version);

  void relistVersion(BaseRepoInfo<I> repoInfo, String packageId, String version);

  void deletePackage(BaseRepoInfo<I> repoInfo, String packageId);

  boolean deleteVersion(BaseRepoInfo<I> repoInfo, String packageId, String version);

  Optional<NuGetVersionInfo> findVersionInfo(
      BaseRepoInfo<I> repoInfo, String packageId, String version);

  List<String> getVersions(BaseRepoInfo<I> repoInfo, String packageId);

  /** Whether the repository has the package, listed or not; ids are compared without case. */
  default boolean packageExists(final BaseRepoInfo<I> repoInfo, final String packageId) {

    try {
      this.getVersions(repoInfo, packageId);
      return true;
    } catch (final ItemNotFoundException _) {
      return false;
    }
  }

  List<NuGetVersionInfo> getVersionInfos(BaseRepoInfo<I> repoInfo, String packageId);

  List<NuGetVersionInfo> getAllVersionInfos(BaseRepoInfo<I> repoInfo, String packageId);

  /**
   * @param prerelease whether pre-release versions count: when they do not, a package that only has
   *     pre-releases is left out
   * @param semVer2 whether SemVer 2.0.0-only versions count: when they do not, a package that only
   *     has such versions is left out
   */
  List<String> autocomplete(
      BaseRepoInfo<I> repoInfo,
      String query,
      int skip,
      int take,
      boolean prerelease,
      boolean semVer2);

  /**
   * @param query a case-insensitive text the version contains; empty lists every version. It is
   *     applied before paging, so it spans all pages.
   */
  Page<NuGetVersionInfo> getVersionInfosPage(
      BaseRepoInfo<I> repoInfo, String packageId, String query, Pageable pageable);

  /**
   * @param prerelease whether pre-release versions count: when they do not, they are left out of
   *     each result's versions, and a package that only has pre-releases is not a result
   * @param semVer2 whether SemVer 2.0.0-only versions count: when they do not, they are left out of
   *     each result's versions, and a package that only has such versions is not a result
   */
  Page<NuGetPackageSearchResult> search(
      BaseRepoInfo<I> repoInfo,
      String query,
      int skip,
      int take,
      boolean prerelease,
      boolean semVer2);

  Page<NuGetPackageSearchResult> searchPage(
      BaseRepoInfo<I> repoInfo,
      String query,
      Pageable pageable,
      boolean prerelease,
      boolean semVer2);

  /** Stores the files of a version whose row {@link #publishVersion} has just written. */
  @FunctionalInterface
  interface PackageFilesWriter {

    /**
     * Writes the files of the version.
     *
     * @param replacesExisting whether the version already had a row and files, which are being
     *     replaced. A writer that fails must not delete files it did not create.
     */
    BaseUsages write(boolean replacesExisting) throws IOException;
  }
}
