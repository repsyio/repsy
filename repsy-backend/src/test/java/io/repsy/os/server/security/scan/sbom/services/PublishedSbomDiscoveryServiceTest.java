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

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import io.repsy.libs.storage.core.dtos.StoragePath;
import io.repsy.libs.storage.core.services.StorageStrategy;
import io.repsy.libs.storage.gateway.encryption.contracts.RepoKeyProvider;
import io.repsy.libs.storage.gateway.encryption.dtos.RepoKey;
import io.repsy.libs.storage.gateway.encryption.strategies.EncryptedStorageStrategy;
import io.repsy.libs.storage.gateway.filesystem.services.FileSystemStorageStrategy;
import io.repsy.os.server.security.scan.sbom.dtos.PublishedSbomCandidate;
import io.repsy.os.server.security.scan.sbom.dtos.PublishedSbomUpload;
import io.repsy.os.server.security.scan.sbom.dtos.SbomTarget;
import io.repsy.protocols.shared.repo.dtos.RepoType;
import io.repsy.protocols.shared.storage.StorageStrategyRegistry;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.FileSystemResource;

@DisplayName("PublishedSbomDiscoveryService")
class PublishedSbomDiscoveryServiceTest {

  private static final UUID REPO_ID = UUID.randomUUID();
  private static final byte[] DOCUMENT = "{}".getBytes(StandardCharsets.UTF_8);
  private static final String SBOM_ENTRY = "demo-1.0.dist-info/sboms/app.cdx.json";

  private final ArtifactSbomService sbomService = mock(ArtifactSbomService.class);
  private final DockerPublishedSbomService dockerSbomService =
      mock(DockerPublishedSbomService.class);
  private final StorageStrategy storage = mock(StorageStrategy.class);
  private final PublishedSbomDiscoveryService service =
      new PublishedSbomDiscoveryService(
          this.sbomService,
          this.dockerSbomService,
          new StorageStrategyRegistry(
              Arrays.stream(RepoType.values())
                  .collect(Collectors.toMap(Function.identity(), type -> this.storage))));

  private static PublishedSbomUpload upload(
      final String repoType,
      final String relativePath,
      final @Nullable String name,
      final @Nullable String version,
      final @Nullable String storagePath) {
    return new PublishedSbomUpload(
        REPO_ID, repoType, "repo", relativePath, name, version, storagePath);
  }

  private static byte[] wheel(final String... entries) throws IOException {
    final var out = new ByteArrayOutputStream();

    try (var zip = new ZipOutputStream(out)) {
      for (final var entry : entries) {
        zip.putNextEntry(new ZipEntry(entry));
        zip.write(DOCUMENT);
        zip.closeEntry();
      }
    }

    return out.toByteArray();
  }

  @Test
  @DisplayName("recognises the Maven SBOM file names")
  void mavenSbomFileNames() {
    assertThat(PublishedSbomDiscoveryService.isMavenSbomFile("lib-1.0-cyclonedx.json")).isTrue();
    assertThat(PublishedSbomDiscoveryService.isMavenSbomFile("lib-1.0.SPDX.JSON")).isTrue();
    assertThat(PublishedSbomDiscoveryService.isMavenSbomFile("lib-1.0-cyclonedx.xml")).isFalse();
    assertThat(PublishedSbomDiscoveryService.isMavenSbomFile("lib-1.0.pom")).isFalse();
  }

  @Test
  @DisplayName("keeps a Maven SBOM as an SBOM of its group, artifact and version")
  void mavenSbom() {
    when(this.storage.get(any(), any())).thenReturn(Optional.of(new ByteArrayResource(DOCUMENT)));

    this.service.discover(
        upload("MAVEN", "/org/acme/lib/1.0/lib-1.0-cyclonedx.json", null, null, null));

    verify(this.sbomService)
        .storePublished(
            new SbomTarget(REPO_ID, "MAVEN", "org.acme:lib", "1.0"),
            DOCUMENT,
            "lib-1.0-cyclonedx.json");
  }

  @Test
  @DisplayName("ignores Maven files that are not an SBOM of the artifact")
  void mavenOtherFiles() {
    this.service.discover(upload("MAVEN", "/org/acme/lib/1.0/lib-1.0.jar", null, null, null));
    this.service.discover(
        upload("MAVEN", "/org/acme/lib/1.0/other-1.0-cyclonedx.json", null, null, null));
    this.service.discover(upload("MAVEN", "/lib/1.0/lib-1.0-cyclonedx.json", null, null, null));

    verifyNoInteractions(this.sbomService, this.storage);
  }

  @Test
  @DisplayName("keeps the SBOMs a wheel carries in its dist-info directory")
  void pypiWheel() throws IOException {
    final var bytes = wheel("demo/__init__.py", SBOM_ENTRY);
    when(this.storage.get(any(), any())).thenReturn(Optional.of(new ByteArrayResource(bytes)));

    this.service.discover(upload("PYPI", "/demo", "demo", "1.0", "demo/demo-1.0-py3-none-any.whl"));

    verify(this.sbomService)
        .storePublished(
            new SbomTarget(REPO_ID, "PYPI", "demo", "1.0"),
            DOCUMENT,
            "demo/demo-1.0-py3-none-any.whl!" + SBOM_ENTRY);
  }

  @Test
  @DisplayName("reads the SBOMs of a wheel that is a file on disk")
  void pypiWheelOnDisk(@TempDir final Path dir) throws IOException {
    final var file = dir.resolve("demo.whl");
    Files.write(file, wheel(SBOM_ENTRY, "demo-1.0.dist-info/METADATA"));

    final var candidates =
        PublishedSbomDiscoveryService.wheelSboms(new FileSystemResource(file), "demo.whl");

    assertThat(candidates)
        .singleElement()
        .satisfies(c -> assertThat(c.origin()).isEqualTo("demo.whl!" + SBOM_ENTRY));
  }

  @Test
  @DisplayName("reads the SBOMs of an encrypted wheel through the decrypting stream")
  void pypiWheelEncrypted(@TempDir final Path dir) throws IOException {
    final var repoId = UUID.randomUUID();
    final var key = new RepoKey(UUID.randomUUID(), new byte[RepoKey.KEY_LENGTH]);
    final var keys =
        new RepoKeyProvider() {
          @Override
          public RepoKey getCurrentKey(final UUID id) {
            return key;
          }

          @Override
          public RepoKey getKey(final UUID keyId) {
            return key;
          }
        };
    final var encrypted =
        new EncryptedStorageStrategy(
            new FileSystemStorageStrategy(dir.toString(), dir.resolve("trash").toString()), keys);
    final var path = StoragePath.of(repoId, "demo/demo-1.0-py3-none-any.whl");
    encrypted.write(
        "pypi", path, new ByteArrayInputStream(wheel(SBOM_ENTRY, "demo-1.0.dist-info/METADATA")));

    final var wheel = encrypted.get(path, "pypi").orElseThrow();

    assertThat(wheel.isFile()).isFalse();
    assertThat(PublishedSbomDiscoveryService.wheelSboms(wheel, "demo.whl"))
        .singleElement()
        .satisfies(c -> assertThat(c.origin()).isEqualTo("demo.whl!" + SBOM_ENTRY));
  }

  @Test
  @DisplayName("a file that is not a wheel, or a wheel that is gone, has no SBOMs")
  void pypiNoWheel() {
    when(this.storage.get(any(), any())).thenReturn(Optional.empty());

    this.service.discover(upload("PYPI", "/demo", "demo", "1.0", "demo/demo-1.0.tar.gz"));
    this.service.discover(upload("PYPI", "/demo", "demo", "1.0", "demo/demo-1.0.whl"));
    this.service.discover(upload("PYPI", "/demo", null, null, null));

    verifyNoInteractions(this.sbomService);
  }

  @Test
  @DisplayName("keeps a Docker SBOM for every tag it belongs to")
  void dockerTag() {
    when(this.dockerSbomService.read(REPO_ID, "repo", "app", "v1"))
        .thenReturn(List.of(new PublishedSbomCandidate(List.of("v1", "latest"), DOCUMENT, "o")));

    this.service.discover(upload("DOCKER", "/app/manifests/v1", "app", "v1", null));

    verify(this.sbomService)
        .storePublished(new SbomTarget(REPO_ID, "DOCKER", "app", "v1"), DOCUMENT, "o");
    verify(this.sbomService)
        .storePublished(new SbomTarget(REPO_ID, "DOCKER", "app", "latest"), DOCUMENT, "o");
  }

  @Test
  @DisplayName("a push by digest or of another format is not looked at")
  void ignored() {
    final var digest = "sha256:" + "a".repeat(64);

    this.service.discover(upload("DOCKER", "/app/manifests/" + digest, "app", digest, null));
    this.service.discover(upload("NPM", "/lib", "lib", "1.0", null));

    verifyNoInteractions(this.dockerSbomService, this.sbomService, this.storage);
  }
}
