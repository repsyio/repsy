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
package io.repsy.libs.storage.gateway.encryption.strategies;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.repsy.libs.storage.core.dtos.StaleFile;
import io.repsy.libs.storage.core.dtos.StorageItemInfo;
import io.repsy.libs.storage.core.dtos.StoragePath;
import io.repsy.libs.storage.core.exceptions.InvalidStoragePathException;
import io.repsy.libs.storage.gateway.encryption.format.PathSegmentCipher;
import io.repsy.libs.storage.gateway.filesystem.services.FileSystemStorageStrategy;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** RPS-2967: the names below a repository are stored encrypted and listed in plaintext. */
@DisplayName("Path encryption")
class PathEncryptionTest {

  private static final String REPO = "repo";
  private static final String VERSION_DIR = "com/acme/billing/1.2.0";
  private static final String JAR = VERSION_DIR + "/billing-1.2.0.jar";
  private static final String POM = VERSION_DIR + "/billing-1.2.0.pom";
  private static final String METADATA = "com/acme/billing/maven-metadata.xml";

  /**
   * What the storage must not show: names of packages, versions and files. Each is long enough, or
   * holds a dot, so that a base64url name cannot hold it by chance.
   */
  private static final List<String> SECRETS =
      List.of("acme", "billing", "1.2.0", ".jar", ".pom", "maven-metadata", "sbom.json");

  @TempDir Path base;

  private final UUID repoId = UUID.randomUUID();
  private final InMemoryRepoKeyProvider keys = new InMemoryRepoKeyProvider();
  private EncryptedStorageStrategy storage;

  @BeforeEach
  void setUp() {
    this.storage =
        new EncryptedStorageStrategy(
            new FileSystemStorageStrategy(
                this.base.resolve("data").toString(),
                this.base.resolve("trash").toString(),
                Duration.ZERO),
            this.keys);
  }

  private StoragePath path(final String relative) {
    return StoragePath.of(this.repoId, relative);
  }

  private void write(final String relative) {
    this.storage.write(REPO, this.path(relative), new ByteArrayInputStream(new byte[] {1, 2, 3}));
  }

  /** Every file and directory name under {@code root}, as the storage shows it. */
  private static List<String> rawNames(final Path root) throws IOException {
    try (Stream<Path> walk = Files.walk(root)) {
      return walk.map(root::relativize).map(Path::toString).toList();
    }
  }

  @Test
  @DisplayName("The storage, its trash included, holds no package name, version or file name")
  void storageShowsNoNames() throws Exception {
    this.write(JAR);
    this.write(POM);
    this.write(METADATA);
    final var sbom = StoragePath.ofPath("sbom/" + this.repoId + "/sbom.json");
    this.storage.write(REPO, sbom, new ByteArrayInputStream(new byte[] {4}));
    this.storage.delete(this.path(POM));

    final var data = rawNames(this.base.resolve("data"));
    assertThat(data).contains(this.repoId.toString(), "sbom/" + this.repoId).hasSizeGreaterThan(8);
    assertThat(String.join("\n", data)).doesNotContain(SECRETS);
    assertThat(String.join("\n", rawNames(this.base.resolve("trash"))))
        .contains(this.repoId.toString())
        .doesNotContain(SECRETS);
  }

  @Test
  @DisplayName("The same name in two directories is stored under two names")
  void sameNameDiffersByDirectory() {
    final var first = this.storage.storedPath(this.path("a/1.0.0")).getPath();
    final var second = this.storage.storedPath(this.path("b/1.0.0")).getPath();

    assertThat(first.substring(first.lastIndexOf('/')))
        .isNotEqualTo(second.substring(second.lastIndexOf('/')));
    assertThat(this.storage.storedPath(this.path("a/1.0.0")).getPath()).isEqualTo(first);
    assertThat(this.storage.storedPath(this.path("/a//1.0.0/")).getPath()).isEqualTo(first + "/");
    assertThat(this.storage.storedPath(this.path("")).getPath()).isEqualTo(this.repoId.toString());
  }

  @Test
  @DisplayName("The listings, stale files and the read answer plaintext names")
  void listingsAnswerPlaintext() throws IOException {
    this.write(JAR);
    this.write(POM);
    this.write(METADATA);

    assertThat(this.storage.listDirectoryContents(this.path("com/acme/billing")))
        .extracting(StorageItemInfo::getName)
        .containsExactly("1.2.0/", "maven-metadata.xml");
    assertThat(this.storage.listDirectoryContents(this.path("")))
        .extracting(StorageItemInfo::getName)
        .containsExactly("com/");
    assertThat(this.storage.listStaleFiles(this.path(VERSION_DIR), Instant.now().plusSeconds(60)))
        .extracting(StaleFile::name)
        .containsExactlyInAnyOrder("billing-1.2.0.jar", "billing-1.2.0.pom");

    final var tree = this.storage.listStorageItems(this.path(VERSION_DIR));
    assertThat(tree)
        .filteredOn(item -> !item.isDirectory())
        .extracting(StorageItemInfo::getName)
        .containsExactlyInAnyOrder("billing-1.2.0.jar", "billing-1.2.0.pom");
    assertThat(tree)
        .extracting(StorageItemInfo::getPath)
        .anySatisfy(p -> assertThat(p).endsWith("/" + this.repoId + "/" + JAR))
        .anySatisfy(p -> assertThat(p).endsWith("/" + this.repoId + "/" + VERSION_DIR));
    assertThat(this.storage.listStorageItems(this.path("")))
        .extracting(StorageItemInfo::getName)
        .contains(this.repoId.toString(), "com", "acme", "maven-metadata.xml");
    assertThat(this.storage.get(this.path(JAR), REPO).orElseThrow().getFilename())
        .isEqualTo("billing-1.2.0.jar");
  }

  @Test
  @DisplayName("The listings can be changed by the caller, as the wrapped strategy's can")
  void listingsAreMutable() {
    this.write(JAR);
    final var up = StorageItemInfo.builder().name("../").directory(true).build();

    assertThat(this.storage.listDirectoryContents(this.path(VERSION_DIR)).add(up)).isTrue();
    assertThat(this.storage.listStorageItems(this.path(VERSION_DIR)).add(up)).isTrue();
    assertThat(
            this.storage
                .listStaleFiles(this.path(VERSION_DIR), Instant.now())
                .add(new StaleFile("x", 1)))
        .isTrue();
  }

  @Test
  @DisplayName("A name that does not decrypt is left out of the listings")
  void foreignNamesAreLeftOut() throws IOException {
    this.write(JAR);
    final var versionDir =
        this.base
            .resolve("data")
            .resolve(this.storage.storedPath(this.path(VERSION_DIR)).getPath());
    Files.writeString(versionDir.resolve("plain.jar"), "written before the encryption");
    Files.createDirectory(versionDir.resolve("plain-dir"));

    assertThat(this.storage.listDirectoryContents(this.path(VERSION_DIR)))
        .extracting(StorageItemInfo::getName)
        .containsExactly("billing-1.2.0.jar");
    assertThat(this.storage.listStorageItems(this.path(VERSION_DIR)))
        .extracting(StorageItemInfo::getName)
        .containsExactlyInAnyOrder("1.2.0", "billing-1.2.0.jar");
    assertThat(this.storage.listStaleFiles(this.path(VERSION_DIR), Instant.now().plusSeconds(60)))
        .extracting(StaleFile::name)
        .containsExactly("billing-1.2.0.jar");
  }

  @Test
  @DisplayName("A direct path keeps the segments up to its repository and lists in plaintext")
  void directPathsKeepTheRepository() {
    final var sbom = StoragePath.ofPath("sbom/" + this.repoId + "/x.cdx.json");
    this.storage.write(REPO, sbom, new ByteArrayInputStream(new byte[] {1}));

    assertThat(this.storage.storedPath(sbom).getPath()).startsWith("sbom/" + this.repoId + "/");
    assertThat(this.storage.listDirectoryContents(StoragePath.ofPath("sbom/" + this.repoId)))
        .extracting(StorageItemInfo::getName)
        .containsExactly("x.cdx.json");
    assertThat(this.storage.listDirectoryContents(StoragePath.ofPath("sbom")))
        .extracting(StorageItemInfo::getName)
        .containsExactly(this.repoId + "/");
    assertThat(this.storage.storedPath(StoragePath.ofPath("sbom/" + this.repoId + "/")).getPath())
        .isEqualTo("sbom/" + this.repoId + "/");
    assertThat(this.storage.storedPath(StoragePath.ofPath("loose/name")).getPath())
        .isEqualTo("loose/name");
  }

  @Test
  @DisplayName("A directory made by name is stored encrypted below its repository")
  void createDirectoryEncrypts() {
    this.storage.createDirectory(this.repoId + "/billing");

    assertThat(this.storage.listDirectoryContents(this.path("")))
        .extracting(StorageItemInfo::getName)
        .containsExactly("billing/");
    assertThat(this.base.resolve("data").resolve(this.repoId.toString()).resolve("billing"))
        .doesNotExist();
  }

  @Test
  @DisplayName("A rename stores the digest encrypted next to the object")
  void renameEncryptsTheDigest() throws IOException {
    this.write("blobs/upload-1");

    this.storage.renameObject(this.path("blobs/upload-1"), "sha256:abc");

    try (var in =
        this.storage.get(this.path("blobs/sha256:abc"), REPO).orElseThrow().getInputStream()) {
      assertThat(in.readAllBytes()).containsExactly(1, 2, 3);
    }
    assertThat(this.storage.listDirectoryContents(this.path("blobs")))
        .extracting(StorageItemInfo::getName)
        .containsExactly("sha256:abc");
  }

  @ParameterizedTest
  @ValueSource(strings = {"", ".", "..", "../x", "a/b", "a\\b"})
  @DisplayName("A rename to a name that leaves the directory is refused before it is encrypted")
  void renameRefusesPaths(final String digest) {
    final var upload = this.path("blobs/upload-1");

    assertThatThrownBy(() -> this.storage.renameObject(upload, digest))
        .isInstanceOf(InvalidStoragePathException.class);
  }

  @ParameterizedTest
  @ValueSource(strings = {"a/./b", "./a"})
  @DisplayName("A dot segment is refused instead of being stored under a name")
  void dotSegmentsAreRefused(final String relative) {
    final var path = this.path(relative);

    assertThatThrownBy(() -> this.storage.storedPath(path))
        .isInstanceOf(InvalidStoragePathException.class)
        .hasMessage("invalidStoragePath");
  }

  @Test
  @DisplayName("A segment or a path too long once encrypted is refused with the reason")
  void lengthIsCapped() {
    final var longSegment = this.path("dir/" + "x".repeat(PathSegmentCipher.MAX_NAME_LENGTH + 1));
    final var deep = this.path(String.join("/", java.util.Collections.nCopies(8, "y".repeat(100))));

    assertThatThrownBy(() -> this.storage.storedPath(longSegment))
        .isInstanceOf(InvalidStoragePathException.class)
        .hasMessageContaining("an encrypted name can hold");
    assertThatThrownBy(() -> this.storage.storedPath(deep))
        .isInstanceOf(InvalidStoragePathException.class)
        .hasMessageContaining("above the " + StoredPathMapper.MAX_STORED_PATH_LENGTH);
  }

  /**
   * The length budget, measured on long real paths: every segment grows by 16 bytes and a third,
   * and the result stays well below the limits (255 per segment, 1024 per S3 key).
   */
  @ParameterizedTest
  @ValueSource(
      strings = {
        "org/apache/maven/plugins/maven-surefire-report-plugin/3.5.2/"
            + "maven-surefire-report-plugin-3.5.2-jar-with-dependencies.jar.sha512",
        "github.com/aws/aws-sdk-go-v2/service/applicationautoscaling/@v/v1.34.12.zip",
        "manifests/sha256:4b1ae2f1a5c9b6a1f0d9a3c7e2b8a6d5c4b3a2f1e0d9c8b7a6f5e4d3c2b1a0f9",
        "@angular-devkit/build-angular/-/build-angular-19.2.15-next.1.tgz",
        "io/opentelemetry/instrumentation/opentelemetry-spring-boot-autoconfigure/"
            + "2.11.0-alpha-SNAPSHOT/opentelemetry-spring-boot-autoconfigure-2.11.0-alpha-"
            + "20261222.101112-17-sources.jar"
      })
  @DisplayName("Long real paths stay within the limits")
  void longRealPathsFit(final String relative) {
    final var stored = this.storage.storedPath(this.path(relative)).getPath();
    final var plain = this.path(relative).getPath();

    assertThat(stored.length()).isLessThanOrEqualTo(StoredPathMapper.MAX_STORED_PATH_LENGTH);
    assertThat(stored.split("/")).allSatisfy(s -> assertThat(s.length()).isLessThanOrEqualTo(255));
    // About 4/3 plus 22 characters per segment below the repository.
    assertThat(stored.length()).isLessThan(plain.length() * 2 + 22 * relative.split("/").length);
  }

  @Test
  @DisplayName("A backend that names tree items by their whole key gets them back in plaintext")
  void keyNamedTreeItems() {
    final var data = this.base.resolve("data");
    final var keyNamed =
        new EncryptedStorageStrategy(
            new FileSystemStorageStrategy(data.toString(), this.base.resolve("trash").toString()) {
              @Override
              public List<StorageItemInfo> listStorageItems(final StoragePath storagePath) {
                return super.listStorageItems(storagePath).stream()
                    .map(
                        item ->
                            StorageItemInfo.builder()
                                .name(data.relativize(Path.of(item.getPath())).toString())
                                .path(data.relativize(Path.of(item.getPath())).toString())
                                .directory(item.isDirectory())
                                .size(item.getSize())
                                .build())
                    .toList();
              }
            },
            this.keys);
    this.write(JAR);

    assertThat(keyNamed.listStorageItems(this.path(VERSION_DIR)))
        .filteredOn(item -> !item.isDirectory())
        .extracting(StorageItemInfo::getName, StorageItemInfo::getPath)
        .containsExactly(
            org.assertj.core.groups.Tuple.tuple(this.repoId + "/" + JAR, this.repoId + "/" + JAR));
  }

  @Test
  @DisplayName("The names stay after the repository key rotates, so old objects are found")
  void namesSurviveKeyRotation() {
    this.write(JAR);
    final var before = this.storage.storedPath(this.path(JAR)).getPath();

    this.keys.rotate(this.repoId);

    assertThat(this.storage.storedPath(this.path(JAR)).getPath()).isEqualTo(before);
    assertThat(this.storage.get(this.path(JAR), REPO)).isPresent();
  }
}
