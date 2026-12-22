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
package io.repsy.os.server.security.scan.sbom.services;

import io.repsy.libs.storage.core.dtos.StoragePath;
import io.repsy.os.server.security.scan.sbom.dtos.PublishedSbomCandidate;
import io.repsy.os.server.security.scan.sbom.dtos.PublishedSbomUpload;
import io.repsy.os.server.security.scan.sbom.dtos.SbomTarget;
import io.repsy.protocols.shared.repo.dtos.RepoType;
import io.repsy.protocols.shared.storage.StorageStrategyRegistry;
import io.repsy.protocols.shared.utils.BlobDigests;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.zip.ZipFile;
import java.util.zip.ZipInputStream;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;
import org.springframework.core.io.Resource;
import org.springframework.stereotype.Service;

/**
 * Keeps the SBOMs a publisher pushes with a version (RPS-2816), as {@code PUBLISHED} SBOMs of it.
 * Nothing new is uploaded for that: the files clients already push are recognised.
 *
 * <ul>
 *   <li>Maven: the attached artifact the CycloneDX Maven and Gradle plugins deploy ({@code
 *       <artifactId>-<version>-cyclonedx.json}), or an SPDX one ({@code -spdx.json}, {@code
 *       .spdx.json}), of the same version.
 *   <li>PyPI: the SBOMs of a wheel, in {@code <name>.dist-info/sboms/} (PEP 770).
 *   <li>Docker: see {@link DockerPublishedSbomService}.
 * </ul>
 *
 * <p>Only JSON is kept (the XML flavour of CycloneDX is ignored), and only CycloneDX or SPDX. What
 * is not an SBOM, or is too large, is ignored with a log line: it never fails the upload.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PublishedSbomDiscoveryService {

  private static final Set<String> MAVEN_SBOM_SUFFIXES =
      Set.of("-cyclonedx.json", ".cdx.json", "-spdx.json", ".spdx.json");
  private static final Pattern WHEEL_SBOM = Pattern.compile("[^/]+\\.dist-info/sboms/[^/]+\\.json");
  private static final String WHEEL_SUFFIX = ".whl";

  /** Group, artifact, version and file name: a Maven path has at least four segments. */
  private static final int MIN_MAVEN_SEGMENTS = 4;

  private static final long MAX_STREAMED_WHEEL_BYTES = 256L * 1024 * 1024;

  private final ArtifactSbomService sbomService;
  private final DockerPublishedSbomService dockerSbomService;
  private final StorageStrategyRegistry storageStrategyRegistry;

  /** Keeps the SBOMs that the write pushed, if any. Never throws for a file it cannot use. */
  public void discover(final PublishedSbomUpload upload) {
    switch (upload.repoType()) {
      case "MAVEN" -> this.discoverMaven(upload);
      case "PYPI" -> this.discoverPypi(upload);
      case "DOCKER" -> this.discoverDocker(upload);
      default -> {
        // Other formats have no publisher SBOM convention yet.
      }
    }
  }

  private void discoverMaven(final PublishedSbomUpload upload) {
    final var path = upload.relativePath();
    final var segments = Arrays.stream(path.split("/")).filter(s -> !s.isEmpty()).toList();

    if (segments.size() < MIN_MAVEN_SEGMENTS) {
      return;
    }

    final var fileName = segments.getLast();
    final var version = segments.get(segments.size() - 2);
    final var artifactId = segments.get(segments.size() - 3);

    if (!fileName.startsWith(artifactId + "-") || !isMavenSbomFile(fileName)) {
      return;
    }

    final var groupId = String.join(".", segments.subList(0, segments.size() - 3));
    final var bytes = this.read(RepoType.MAVEN, upload, path);

    if (bytes != null) {
      this.sbomService.storePublished(
          target(upload, groupId + ":" + artifactId, version), bytes, fileName);
    }
  }

  static boolean isMavenSbomFile(final String fileName) {
    final var name = fileName.toLowerCase(Locale.ROOT);

    return MAVEN_SBOM_SUFFIXES.stream().anyMatch(name::endsWith);
  }

  private void discoverPypi(final PublishedSbomUpload upload) {
    final var storagePath = wheelPath(upload).orElse(null);
    final var name = upload.artifactName();
    final var version = upload.artifactVersion();

    if (storagePath == null || name == null || version == null) {
      return;
    }

    final var resource =
        this.storageStrategyRegistry
            .get(RepoType.PYPI)
            .get(StoragePath.of(upload.repoId(), storagePath), upload.repoName());

    if (resource.isEmpty()) {
      return;
    }

    final var target = target(upload, name, version);

    for (final var candidate : wheelSboms(resource.get(), storagePath)) {
      this.sbomService.storePublished(target, candidate.bytes(), candidate.origin());
    }
  }

  private static Optional<String> wheelPath(final PublishedSbomUpload upload) {
    return Optional.ofNullable(upload.storagePath())
        .filter(path -> path.toLowerCase(Locale.ROOT).endsWith(WHEEL_SUFFIX));
  }

  /**
   * The SBOM files of a wheel (PEP 770), at most one of each name. Only a plain file on disk is
   * opened as a file; anything else is read through its stream. With the storage encryption on
   * (RPS-2950) the storage answers a resource that is not a file, so the stored ciphertext is never
   * opened past the decryption.
   */
  static List<PublishedSbomCandidate> wheelSboms(final Resource wheel, final String origin) {
    try {
      if (wheel.isFile()) {
        return wheelSbomsOfFile(wheel, origin);
      }

      if (wheel.contentLength() > MAX_STREAMED_WHEEL_BYTES) {
        log.info("Not looking for SBOMs in the wheel {}: it is too large to stream", origin);
        return List.of();
      }

      try (var in = wheel.getInputStream()) {
        return wheelSbomsOfStream(in, origin);
      }
    } catch (final IOException exception) {
      log.info("Could not read the wheel {} for SBOMs", origin, exception);
      return List.of();
    }
  }

  private static List<PublishedSbomCandidate> wheelSbomsOfFile(
      final Resource wheel, final String origin) throws IOException {

    final var candidates = new ArrayList<PublishedSbomCandidate>();

    try (var zip = new ZipFile(wheel.getFile())) {
      for (final var entry : zip.stream().toList()) {
        if (isWheelSbom(entry.getName(), entry.getSize())) {
          try (var in = zip.getInputStream(entry)) {
            candidates.add(candidate(in, origin, entry.getName()));
          }
        }
      }
    }

    return candidates;
  }

  private static List<PublishedSbomCandidate> wheelSbomsOfStream(
      final InputStream in, final String origin) throws IOException {

    final var candidates = new ArrayList<PublishedSbomCandidate>();

    try (var zip = new ZipInputStream(in)) {
      for (var entry = zip.getNextEntry(); entry != null; entry = zip.getNextEntry()) {
        if (isWheelSbom(entry.getName(), entry.getSize())) {
          candidates.add(candidate(zip, origin, entry.getName()));
        }
      }
    }

    return candidates;
  }

  private static boolean isWheelSbom(final String entryName, final long size) {
    return WHEEL_SBOM.matcher(entryName).matches()
        && size <= ArtifactSbomService.MAX_PUBLISHED_BYTES;
  }

  private static PublishedSbomCandidate candidate(
      final InputStream in, final String origin, final String entryName) throws IOException {
    return new PublishedSbomCandidate(
        List.of(),
        in.readNBytes((int) ArtifactSbomService.MAX_PUBLISHED_BYTES + 1),
        origin + "!" + entryName);
  }

  private void discoverDocker(final PublishedSbomUpload upload) {
    final var imageName = upload.artifactName();
    final var tagName = upload.artifactVersion();

    if (imageName == null || tagName == null || BlobDigests.startsWithDigestPrefix(tagName)) {
      return;
    }

    for (final var candidate :
        this.dockerSbomService.read(upload.repoId(), upload.repoName(), imageName, tagName)) {
      for (final var version : candidate.versions()) {
        this.sbomService.storePublished(
            target(upload, imageName, version), candidate.bytes(), candidate.origin());
      }
    }
  }

  private byte @Nullable [] read(
      final RepoType repoType, final PublishedSbomUpload upload, final String path) {

    final var resource =
        this.storageStrategyRegistry
            .get(repoType)
            .get(StoragePath.of(upload.repoId(), path), upload.repoName());

    if (resource.isEmpty()) {
      return null;
    }

    try (var in = resource.get().getInputStream()) {
      return in.readNBytes((int) ArtifactSbomService.MAX_PUBLISHED_BYTES + 1);
    } catch (final IOException exception) {
      throw new UncheckedIOException("Failed to read " + path, exception);
    }
  }

  private static SbomTarget target(
      final PublishedSbomUpload upload, final String artifactName, final String version) {
    return new SbomTarget(upload.repoId(), upload.repoType(), artifactName, version);
  }
}
