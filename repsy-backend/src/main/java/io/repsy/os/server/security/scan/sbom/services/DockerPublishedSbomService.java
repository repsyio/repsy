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
import io.repsy.libs.storage.core.services.StorageStrategy;
import io.repsy.os.server.protocols.docker.shared.layer.repositories.LayerRepository;
import io.repsy.os.server.protocols.docker.shared.tag.entities.Manifest;
import io.repsy.os.server.protocols.docker.shared.tag.repositories.ManifestRepository;
import io.repsy.os.server.protocols.docker.shared.tag.repositories.TagRepository;
import io.repsy.os.server.security.scan.sbom.dtos.PublishedSbomCandidate;
import io.repsy.os.server.security.scan.sbom.utils.SbomDocumentUtils;
import io.repsy.protocols.docker.shared.utils.ManifestNameGenerator;
import io.repsy.protocols.shared.repo.dtos.RepoType;
import io.repsy.protocols.shared.storage.StorageStrategyRegistry;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Finds the SBOMs a Docker push carries (RPS-2816): the attestation manifests BuildKit puts in an
 * image index ({@code docker buildx build --sbom=true}), and the referrers tag schema of cosign and
 * oras ({@code sha256-<digest>.sbom} or {@code .att}), which belongs to the tags of that digest.
 * The OCI referrers API is not served (RPS-1489), so it is not read.
 */
@Slf4j
@Service
public class DockerPublishedSbomService {

  private static final Pattern REFERRER_TAG = Pattern.compile("sha256-([0-9a-f]{64})\\.(sbom|att)");
  private static final String REFERENCE_TYPE = "vnd.docker.reference.type";
  private static final String ATTESTATION_MANIFEST = "attestation-manifest";
  private static final String PREDICATE_TYPE = "in-toto.io/predicate-type";
  private static final String ANNOTATIONS = "annotations";
  private static final String DIGEST = "digest";
  private static final String MANIFESTS = "/manifests/";
  private static final String BLOBS = "/blobs/";

  private final TagRepository tagRepository;
  private final ManifestRepository manifestRepository;
  private final LayerRepository layerRepository;
  private final ObjectMapper objectMapper;
  private final StorageStrategy storage;

  public DockerPublishedSbomService(
      final TagRepository tagRepository,
      final ManifestRepository manifestRepository,
      final LayerRepository layerRepository,
      final ObjectMapper objectMapper,
      final StorageStrategyRegistry storageStrategyRegistry) {
    this.tagRepository = tagRepository;
    this.manifestRepository = manifestRepository;
    this.layerRepository = layerRepository;
    this.objectMapper = objectMapper;
    this.storage = storageStrategyRegistry.get(RepoType.DOCKER);
  }

  /** The SBOMs the push of {@code imageName:tagName} carries. */
  @Transactional(readOnly = true)
  public List<PublishedSbomCandidate> read(
      final UUID repoId, final String repoName, final String imageName, final String tagName) {

    final var tag =
        this.tagRepository.findByImageRepoIdAndImageNameAndName(repoId, imageName, tagName);

    if (tag.isEmpty()) {
      return List.of();
    }

    final var imageId = tag.get().getImage().getId();
    final var manifest = this.readManifest(repoId, repoName, imageName, tag.get().getManifest());

    if (manifest == null) {
      return List.of();
    }

    final var referrer = REFERRER_TAG.matcher(tagName);

    if (referrer.matches()) {
      final var versions =
          this.tagRepository
              .findNamesByImageIdAndDigest(imageId, "sha256:" + referrer.group(1))
              .stream()
              .filter(name -> !REFERRER_TAG.matcher(name).matches())
              .toList();

      return versions.isEmpty()
          ? List.of()
          : this.layerFiles(repoId, repoName, manifest, versions, tagName, false);
    }

    return this.attestationFiles(repoId, repoName, imageName, tagName, imageId, manifest);
  }

  /** The SBOM layers of the attestation manifests BuildKit lists in the index of the tag. */
  private List<PublishedSbomCandidate> attestationFiles(
      final UUID repoId,
      final String repoName,
      final String imageName,
      final String tagName,
      final UUID imageId,
      final JsonNode index) {

    final var candidates = new ArrayList<PublishedSbomCandidate>();

    for (final var entry : index.path("manifests")) {
      if (!ATTESTATION_MANIFEST.equals(entry.path(ANNOTATIONS).path(REFERENCE_TYPE).asString(""))) {
        continue;
      }

      this.manifestRepository
          .findByImageIdAndAnyDigest(imageId, entry.path(DIGEST).asString(""))
          .map(attestation -> this.readManifest(repoId, repoName, imageName, attestation))
          .ifPresent(
              attestation ->
                  candidates.addAll(
                      this.layerFiles(
                          repoId, repoName, attestation, List.of(tagName), tagName, true)));
    }

    return candidates;
  }

  private List<PublishedSbomCandidate> layerFiles(
      final UUID repoId,
      final String repoName,
      final JsonNode manifest,
      final List<String> versions,
      final String origin,
      final boolean sbomPredicatesOnly) {

    final var candidates = new ArrayList<PublishedSbomCandidate>();

    for (final var layer : manifest.path("layers")) {
      final var predicateType = layer.path(ANNOTATIONS).path(PREDICATE_TYPE);

      if (sbomPredicatesOnly
          && !SbomDocumentUtils.isSbomPredicateType(
              predicateType.isString() ? predicateType.asString() : null)) {
        continue;
      }

      final var digest = layer.path(DIGEST).asString("");

      this.readBlob(repoId, repoName, digest, layer.path("size").asLong(0))
          .ifPresent(
              bytes ->
                  candidates.add(
                      new PublishedSbomCandidate(versions, bytes, origin + " " + digest)));
    }

    return candidates;
  }

  private Optional<byte[]> readBlob(
      final UUID repoId, final String repoName, final String digest, final long size) {

    if (digest.isEmpty() || size > ArtifactSbomService.MAX_PUBLISHED_BYTES) {
      return Optional.empty();
    }

    final var bytes = this.readFile(repoId, repoName, BLOBS + digest);

    if (bytes != null) {
      return Optional.of(bytes);
    }

    // A blob pushed before the rename to its digest is stored under its layer id.
    return this.layerRepository
        .findByRepoIdAndDigest(repoId, digest)
        .flatMap(
            layer -> Optional.ofNullable(this.readFile(repoId, repoName, BLOBS + layer.getId())));
  }

  private @Nullable JsonNode readManifest(
      final UUID repoId, final String repoName, final String imageName, final Manifest manifest) {

    final var fileName =
        ManifestNameGenerator.fileName(
            repoId, imageName, manifest.getDigest(), manifest.getStorageName());

    return this.readJson(repoId, repoName, MANIFESTS + fileName);
  }

  private @Nullable JsonNode readJson(final UUID repoId, final String repoName, final String path) {
    final var bytes = this.readFile(repoId, repoName, path);

    if (bytes == null) {
      return null;
    }

    try {
      return this.objectMapper.readTree(bytes);
    } catch (final JacksonException exception) {
      log.debug("Docker manifest {} is not JSON", path, exception);
      return null;
    }
  }

  private byte @Nullable [] readFile(final UUID repoId, final String repoName, final String path) {
    final var resource = this.storage.get(StoragePath.of(repoId, path), repoName);

    if (resource.isEmpty()) {
      return null;
    }

    try (var in = resource.get().getInputStream()) {
      return in.readNBytes((int) ArtifactSbomService.MAX_PUBLISHED_BYTES + 1);
    } catch (final IOException exception) {
      throw new UncheckedIOException("Failed to read " + path, exception);
    }
  }
}
