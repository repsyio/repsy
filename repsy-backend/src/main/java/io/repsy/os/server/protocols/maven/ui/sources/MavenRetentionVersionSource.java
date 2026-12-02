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
package io.repsy.os.server.protocols.maven.ui.sources;

import io.repsy.libs.storage.core.dtos.BaseUsages;
import io.repsy.os.server.protocols.maven.shared.artifact.dtos.ArtifactVersionRetentionItem;
import io.repsy.os.server.protocols.maven.shared.artifact.repositories.ArtifactVersionRepository;
import io.repsy.os.server.protocols.maven.shared.artifact.services.SnapshotBuildService;
import io.repsy.os.server.protocols.maven.shared.artifact.services.components.ArtifactDeleter;
import io.repsy.os.server.protocols.shared.retention.dtos.RetentionVersion;
import io.repsy.os.server.protocols.shared.retention.sources.RetentionVersionSource;
import io.repsy.os.shared.repo.dtos.RepoInfo;
import io.repsy.protocols.maven.shared.artifact.dtos.ArtifactVersionType;
import io.repsy.protocols.maven.shared.utils.SnapshotNameUtils;
import io.repsy.protocols.shared.repo.dtos.RepoType;
import java.io.IOException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.codehaus.plexus.util.xml.pull.XmlPullParserException;
import org.springframework.stereotype.Component;

/**
 * The Maven side of the retention policy (RPS-2801).
 *
 * <ul>
 *   <li>A release (or plugin) version is one candidate, {@code group:artifact} {@code version},
 *       deleted through the panel's delete-version path ({@link ArtifactDeleter}), so the
 *       artifact-level {@code maven-metadata.xml}, the rows and the deletion events stay right. The
 *       version the artifact's {@code <release>} names is pinned while it is the artifact's only
 *       release.
 *   <li>A {@code SNAPSHOT} version is not a candidate itself: its timestamped builds are, grouped
 *       per {@code group:artifact:version} so {@code keepLastN} keeps the newest builds of each
 *       snapshot, and they are prereleases. The newest build is pinned, and {@link
 *       SnapshotBuildService} refuses it too, so a snapshot always resolves.
 * </ul>
 *
 * The release versions come from one query; the builds from one listing of each {@code SNAPSHOT}
 * version directory, since the builds are files, not rows.
 */
@Component
@RequiredArgsConstructor
public class MavenRetentionVersionSource implements RetentionVersionSource {

  private static final char SEPARATOR = ':';

  private final ArtifactVersionRepository artifactVersionRepository;
  private final ArtifactDeleter artifactDeleter;
  private final SnapshotBuildService snapshotBuildService;

  @Override
  public RepoType repoType() {

    return RepoType.MAVEN;
  }

  @Override
  public List<RetentionVersion> findVersions(final RepoInfo repoInfo) {

    final var repoId = repoInfo.getStorageKey();
    final var items = this.artifactVersionRepository.findRetentionItemsByRepoId(repoId);
    final Map<String, Long> releaseCounts =
        items.stream()
            .filter(item -> !isSnapshot(item))
            .collect(
                Collectors.groupingBy(
                    MavenRetentionVersionSource::packageNameOf, Collectors.counting()));
    final var versions = new ArrayList<RetentionVersion>();

    for (final var item : items) {
      final var packageName = packageNameOf(item);

      if (isSnapshot(item)) {
        versions.addAll(this.findBuilds(repoId, item, packageName));
        continue;
      }

      final var pinned =
          item.versionName().equals(item.release())
              && releaseCounts.getOrDefault(packageName, 0L) == 1L;

      versions.add(
          RetentionVersion.of(
              packageName,
              item.versionName(),
              Objects.requireNonNullElseGet(item.createdAt(), Instant::now),
              false,
              pinned,
              null));
    }

    return versions;
  }

  @Override
  public BaseUsages deleteVersion(final RepoInfo repoInfo, final RetentionVersion version)
      throws IOException {

    final var packageName = version.packageName();
    final var separator = packageName.lastIndexOf(SEPARATOR);
    final var groupName = packageName.substring(0, separator);
    final var artifactName = packageName.substring(separator + 1);

    if (!version.groupKey().equals(packageName)) {
      final var snapshotVersion =
          version.groupKey().substring(version.groupKey().lastIndexOf(SEPARATOR) + 1);

      return this.snapshotBuildService.deleteBuild(
          repoInfo, groupName, artifactName, snapshotVersion, version.version());
    }

    try {
      return this.artifactDeleter
          .deleteArtifactVersion(repoInfo, groupName, artifactName, version.version())
          .getSecond();
    } catch (final XmlPullParserException e) {
      throw new IOException(e);
    }
  }

  /** Every build of a {@code SNAPSHOT} version, the newest pinned. */
  private List<RetentionVersion> findBuilds(
      final UUID repoId, final ArtifactVersionRetentionItem item, final String packageName) {

    final var builds =
        this.snapshotBuildService.findBuilds(
            repoId, item.groupName(), item.artifactName(), item.versionName());

    if (builds.isEmpty()) {
      return List.of();
    }

    final var groupKey = packageName + SEPARATOR + item.versionName();
    final var newest = builds.getLast().buildVersion();

    return builds.stream()
        .map(
            build ->
                new RetentionVersion(
                    packageName,
                    groupKey,
                    build.buildVersion(),
                    build.uploadedAt(),
                    true,
                    build.buildVersion().equals(newest),
                    build.size()))
        .toList();
  }

  private static boolean isSnapshot(final ArtifactVersionRetentionItem item) {

    return item.type() == ArtifactVersionType.SNAPSHOT
        || SnapshotNameUtils.isSnapshot(item.versionName());
  }

  private static String packageNameOf(final ArtifactVersionRetentionItem item) {

    return item.groupName() + SEPARATOR + item.artifactName();
  }
}
