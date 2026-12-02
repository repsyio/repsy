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
package io.repsy.os.server.protocols.maven.shared.artifact.services;

import io.repsy.core.error_handling.exceptions.ItemNotFoundException;
import io.repsy.libs.storage.core.dtos.BaseUsages;
import io.repsy.libs.storage.core.dtos.StorageItemInfo;
import io.repsy.libs.storage.core.dtos.StoragePath;
import io.repsy.os.server.protocols.maven.shared.artifact.dtos.SnapshotBuildItem;
import io.repsy.os.server.protocols.maven.shared.storage.services.MavenStorageService;
import io.repsy.os.shared.repo.dtos.RepoInfo;
import io.repsy.protocols.maven.shared.utils.SnapshotNameUtils;
import io.repsy.protocols.shared.constants.ProtocolErrorCodes;
import java.io.IOException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * Prunes the timestamped builds of a {@code SNAPSHOT} version (RPS-2801). A {@code mvn deploy} of a
 * snapshot stores every build as its own files ({@code lib-1.0-20261201.101010-7.jar}, its
 * classifiers, checksums and signatures) in the one version directory, under the one version row
 * {@code 1.0-SNAPSHOT}, and the client writes the version-level {@code maven-metadata.xml} that
 * names them. A build is therefore a set of files, not a row: deleting one deletes its files and
 * takes it out of that metadata file, while the version row stays.
 */
@Component
@RequiredArgsConstructor
public class SnapshotBuildService {

  private static final DateTimeFormatter BUILD_TIMESTAMP =
      DateTimeFormatter.ofPattern("yyyyMMdd.HHmmss");

  private final MavenStorageService mavenStorageService;
  private final ArtifactQueryService artifactQueryService;
  private final ArtifactSignatureService artifactSignatureService;

  /**
   * The timestamped builds a {@code SNAPSHOT} version directory holds, oldest first; none when the
   * directory is gone or holds only literal {@code SNAPSHOT} files.
   */
  public List<SnapshotBuildItem> findBuilds(
      final UUID repoId, final String groupName, final String artifactName, final String version) {

    final var files = new LinkedHashMap<String, List<StorageItemInfo>>();

    for (final var item : this.listVersionDirectory(repoId, groupName, artifactName, version)) {
      final var buildVersion =
          item.isDirectory()
              ? null
              : SnapshotNameUtils.snapshotBuildVersionOf(artifactName, version, item.getName());

      if (buildVersion != null) {
        files.computeIfAbsent(buildVersion, k -> new ArrayList<>()).add(item);
      }
    }

    final var fileNames =
        files.values().stream().flatMap(List::stream).map(StorageItemInfo::getName).toList();

    return SnapshotNameUtils.snapshotBuildVersions(artifactName, version, fileNames).stream()
        .map(buildVersion -> toItem(buildVersion, files.getOrDefault(buildVersion, List.of())))
        .toList();
  }

  /**
   * Deletes one build that is not the newest of its {@code SNAPSHOT} version: takes it out of the
   * version-level {@code maven-metadata.xml} first (the step that can refuse, a file that cannot be
   * parsed, before a file is moved), then moves its files to the trash and forgets their verified
   * signatures. The usage is not updated here.
   *
   * @return the usage change, a negative disk usage for the bytes freed
   * @throws ItemNotFoundException when the version or the build is not there
   * @throws IllegalStateException for the newest build, which is never deleted
   */
  public BaseUsages deleteBuild(
      final RepoInfo repoInfo,
      final String groupName,
      final String artifactName,
      final String version,
      final String buildVersion)
      throws IOException {

    final var repoId = repoInfo.getStorageKey();

    this.artifactQueryService.requireArtifactVersion(repoId, groupName, artifactName, version);

    final var builds =
        this.findBuilds(repoId, groupName, artifactName, version).stream()
            .map(SnapshotBuildItem::buildVersion)
            .toList();

    if (!builds.contains(buildVersion)) {
      throw new ItemNotFoundException(ProtocolErrorCodes.ARTIFACT_VERSION_NOT_FOUND);
    }

    final var newest = builds.getLast();

    if (newest.equals(buildVersion)) {
      throw new IllegalStateException(
          "The newest build " + buildVersion + " of a SNAPSHOT version is never deleted");
    }

    final var metadataUsages =
        this.mavenStorageService.deleteSnapshotBuildFromMetadata(
            repoInfo, groupName, artifactName, version, buildVersion, newest);

    final var freed =
        this.mavenStorageService.deleteSnapshotBuild(
            repoId, groupName, artifactName, version, buildVersion);

    this.artifactSignatureService.forgetSnapshotBuild(
        repoId, groupName, artifactName, version, buildVersion);

    return BaseUsages.ofDisk(metadataUsages.getDiskUsage() - freed);
  }

  private List<StorageItemInfo> listVersionDirectory(
      final UUID repoId, final String groupName, final String artifactName, final String version) {

    final var versionPath =
        this.mavenStorageService.getPath(groupName, artifactName).resolve(version).normalize();

    try {
      // The directory ends with a slash: an S3 listing of the bare prefix returns the directory
      // itself and none of its files (RPS-2726).
      return this.mavenStorageService.getItems(StoragePath.of(repoId, versionPath + "/"));
    } catch (final ItemNotFoundException _) {
      return List.of();
    }
  }

  /**
   * The build with the bytes of its files and the time it is stamped with, which Maven takes in UTC
   * when it deploys it. A stamp that is no date falls back to the oldest file's creation time.
   */
  private static SnapshotBuildItem toItem(
      final String buildVersion, final List<StorageItemInfo> files) {

    final var size =
        files.stream()
            .map(StorageItemInfo::getSize)
            .filter(Objects::nonNull)
            .mapToLong(s -> s)
            .sum();

    return new SnapshotBuildItem(buildVersion, size, uploadedAt(buildVersion, files));
  }

  private static Instant uploadedAt(final String buildVersion, final List<StorageItemInfo> files) {

    final var build = Objects.requireNonNull(SnapshotNameUtils.timestampedBuildOf(buildVersion));

    try {
      return LocalDateTime.parse(build.timestamp(), BUILD_TIMESTAMP).toInstant(ZoneOffset.UTC);
    } catch (final DateTimeParseException _) {
      return files.stream()
          .map(StorageItemInfo::getCreatedAt)
          .filter(Objects::nonNull)
          .min(Instant::compareTo)
          .orElseGet(Instant::now);
    }
  }
}
