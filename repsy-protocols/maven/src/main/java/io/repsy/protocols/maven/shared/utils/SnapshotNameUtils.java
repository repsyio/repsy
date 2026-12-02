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
package io.repsy.protocols.maven.shared.utils;

import io.repsy.libs.storage.core.dtos.StorageItemInfo;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;
import lombok.experimental.UtilityClass;
import org.jspecify.annotations.Nullable;

@UtilityClass
public class SnapshotNameUtils {

  static final String SNAPSHOT_SUFFIX = "SNAPSHOT";

  private static final String SNAPSHOT_BUILD_MARKER = "(?:SNAPSHOT|(\\d{8}\\.\\d{6})-(\\d+))[.-]";

  private static final String SNAPSHOT_MAIN_FILE_MARKER =
      "(?:SNAPSHOT|(\\d{8}\\.\\d{6})-(\\d+))\\.";

  /** A timestamped build at the start of a file name, after {@code <artifactId>-<base>-}. */
  private static final String TIMESTAMPED_BUILD_MARKER = "(\\d{8}\\.\\d{6})-(\\d+)[.-]";

  /** The timestamp and the build number at the end of a timestamped build version. */
  private static final Pattern BUILD_VERSION_SUFFIX = Pattern.compile("(\\d{8}\\.\\d{6})-(\\d+)$");

  private static final SnapshotBuild LITERAL_SNAPSHOT = new SnapshotBuild("", BigInteger.ZERO);

  public static boolean isSnapshot(final String versionName) {

    return org.apache.maven.artifact.ArtifactUtils.isSnapshot(versionName);
  }

  /**
   * The file names of a version directory that a version needs a verified signature for to count as
   * signed (RPS-1188): the {@linkplain SignatureFileUtils#isSignableFile signable} ones. In a
   * {@code SNAPSHOT} directory only the newest build counts, the files of the highest {@code
   * yyyyMMdd.HHmmss-N} (older builds are superseded and never signed again, and a literal {@code
   * SNAPSHOT} file counts as the oldest build).
   *
   * @param versionPath the version directory, {@code <group>/<artifactId>/<version>}
   * @param fileNames the names of the files directly in it
   */
  public static List<String> filesToSign(
      final String versionPath, final Collection<String> fileNames) {

    final var signable = fileNames.stream().filter(SignatureFileUtils::isSignableFile).toList();
    final var segments = versionPath.split("/", -1);
    final var version = segments[segments.length - 1];

    if (!version.endsWith(SNAPSHOT_SUFFIX) || segments.length < 2) {
      return signable;
    }

    final var stem = version.substring(0, version.length() - SNAPSHOT_SUFFIX.length());
    final var buildPattern =
        Pattern.compile(
            Pattern.quote(segments[segments.length - 2] + "-" + stem) + SNAPSHOT_BUILD_MARKER);

    return newestBuild(signable, buildPattern);
  }

  /**
   * The name of the main POM that a {@code SNAPSHOT} version directory holds for its newest build,
   * see {@link #newestSnapshotMainFileName}. RPS-1370.
   *
   * @param artifactId the artifactId of the version
   * @param version the {@code ...-SNAPSHOT} version, also the name of the directory
   * @param fileNames the names of the files directly in the version directory
   * @return the file name, or {@code null} if the version is not a snapshot or holds no main POM
   */
  public static @Nullable String newestSnapshotPomName(
      final String artifactId, final String version, final Collection<String> fileNames) {

    return newestSnapshotMainFileName(artifactId, version, "pom", fileNames);
  }

  /**
   * The name of the main file with the given extension that a {@code SNAPSHOT} version directory
   * holds for its newest build, as {@code <artifactId>-<version>.<extension>} would be resolved by
   * a client that could not read {@code maven-metadata.xml}: the file of the highest {@code
   * yyyyMMdd.HHmmss-N} build, or the literal {@code
   * <artifactId>-<baseVersion>-SNAPSHOT.<extension>} when no timestamped build is stored (a literal
   * file counts as the oldest build, like in {@link #filesToSign}). A file of another artifact, a
   * classifier file (for example {@code -sources.jar}), a checksum and a signature are not main
   * files. RPS-1370, RPS-1420.
   *
   * @param artifactId the artifactId of the version
   * @param version the {@code ...-SNAPSHOT} version, also the name of the directory
   * @param extension the extension of the main file, without the dot ({@code pom}, {@code jar}...)
   * @param fileNames the names of the files directly in the version directory
   * @return the file name, or {@code null} if the version is not a snapshot or holds no such file
   */
  public static @Nullable String newestSnapshotMainFileName(
      final String artifactId,
      final String version,
      final String extension,
      final Collection<String> fileNames) {

    if (!version.endsWith(SNAPSHOT_SUFFIX)) {
      return null;
    }

    final var stem = version.substring(0, version.length() - SNAPSHOT_SUFFIX.length());
    final var mainFilePattern =
        Pattern.compile(
            Pattern.quote(artifactId + "-" + stem)
                + SNAPSHOT_MAIN_FILE_MARKER
                + Pattern.quote(extension));
    String newestName = null;
    SnapshotBuild newest = null;

    for (final var name : fileNames) {
      final var matcher = mainFilePattern.matcher(name);

      if (!matcher.matches()) {
        continue;
      }

      final var build = snapshotBuildOf(matcher.group(1), matcher.group(2));

      if (newest == null || build.compareTo(newest) > 0) {
        newest = build;
        newestName = name;
      }
    }

    return newestName;
  }

  /**
   * The timestamped version of the build that a file of a {@code SNAPSHOT} version directory
   * belongs to (RPS-2801): {@code 1.0-20261201.101010-7} for {@code lib-1.0-20261201.101010-7.jar},
   * its classifier files ({@code -sources.jar}), checksums and signatures. A literal {@code
   * SNAPSHOT} file, the version-level {@code maven-metadata.xml} and a file of another artifact
   * belong to no build.
   *
   * @param artifactId the artifactId of the version
   * @param version the {@code ...-SNAPSHOT} version, also the name of the directory
   * @param fileName the name of a file directly in the version directory
   * @return the build version, or {@code null} when the file belongs to no timestamped build
   */
  public static @Nullable String snapshotBuildVersionOf(
      final String artifactId, final String version, final String fileName) {

    if (!version.endsWith(SNAPSHOT_SUFFIX)) {
      return null;
    }

    final var stem = version.substring(0, version.length() - SNAPSHOT_SUFFIX.length());
    final var matcher =
        Pattern.compile(Pattern.quote(artifactId + "-" + stem) + TIMESTAMPED_BUILD_MARKER)
            .matcher(fileName);

    return matcher.lookingAt() ? stem + matcher.group(1) + "-" + matcher.group(2) : null;
  }

  /**
   * The timestamped builds the files of a {@code SNAPSHOT} version directory hold, oldest first (by
   * deploy timestamp, then build number), each once (RPS-2801).
   *
   * @see #snapshotBuildVersionOf
   */
  public static List<String> snapshotBuildVersions(
      final String artifactId, final String version, final Collection<String> fileNames) {

    return fileNames.stream()
        .map(name -> snapshotBuildVersionOf(artifactId, version, name))
        .filter(Objects::nonNull)
        .distinct()
        .sorted(Comparator.comparing(SnapshotNameUtils::buildOf))
        .toList();
  }

  /**
   * The {@code <timestamp>} and {@code <buildNumber>} of a timestamped build version, {@code
   * 20261201.101010} and {@code 7} for {@code 1.0-20261201.101010-7}, or {@code null} when the
   * version is not a timestamped build.
   */
  public static @Nullable TimestampedBuild timestampedBuildOf(final String buildVersion) {

    final var matcher = BUILD_VERSION_SUFFIX.matcher(buildVersion);

    return matcher.find()
        ? new TimestampedBuild(matcher.group(1), new BigInteger(matcher.group(2)))
        : null;
  }

  /** The deploy timestamp ({@code yyyyMMdd.HHmmss}) and the build number of a snapshot build. */
  public record TimestampedBuild(String timestamp, BigInteger buildNumber) {}

  private static SnapshotBuild buildOf(final String buildVersion) {

    final var build = timestampedBuildOf(buildVersion);

    return build == null
        ? LITERAL_SNAPSHOT
        : new SnapshotBuild(build.timestamp(), build.buildNumber());
  }

  private static List<String> newestBuild(final List<String> signable, final Pattern buildPattern) {

    final Map<SnapshotBuild, List<String>> builds = new HashMap<>();

    for (final var name : signable) {
      final var matcher = buildPattern.matcher(name);

      if (matcher.lookingAt()) {
        builds
            .computeIfAbsent(
                snapshotBuildOf(matcher.group(1), matcher.group(2)), k -> new ArrayList<>())
            .add(name);
      }
    }

    return builds.entrySet().stream()
        .max(Map.Entry.comparingByKey())
        .map(Map.Entry::getValue)
        .orElse(List.of());
  }

  private static SnapshotBuild snapshotBuildOf(
      final @Nullable String timestamp, final @Nullable String buildNumber) {

    if (timestamp == null || buildNumber == null) {
      return LITERAL_SNAPSHOT;
    }

    return new SnapshotBuild(timestamp, new BigInteger(buildNumber));
  }

  /** A snapshot build, ordered by its deploy timestamp, then its build number. */
  private record SnapshotBuild(String timestamp, BigInteger number)
      implements Comparable<SnapshotBuild> {

    @Override
    public int compareTo(final SnapshotBuild other) {
      return Comparator.comparing(SnapshotBuild::timestamp)
          .thenComparing(SnapshotBuild::number)
          .compare(this, other);
    }
  }

  /**
   * The names of the files that sit directly in the version directory {@code versionPath}
   * (repo-relative, {@code <group>/<artifactId>/<version>}) among the {@code items} of a storage
   * listing. Directories are skipped, and so are the files of nested directories, which a recursive
   * listing also returns but which are not files of this version.
   */
  public static List<String> versionDirFileNames(
      final String versionPath, final List<StorageItemInfo> items) {

    return items.stream()
        .filter(item -> !item.isDirectory())
        .filter(
            item ->
                item.getPath()
                    .replace("\\", "/")
                    .endsWith("/" + versionPath + "/" + item.getName()))
        .map(StorageItemInfo::getName)
        .toList();
  }
}
