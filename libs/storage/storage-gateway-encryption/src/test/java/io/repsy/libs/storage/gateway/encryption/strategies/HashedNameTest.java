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

import io.repsy.libs.storage.core.dtos.StorageItemInfo;
import io.repsy.libs.storage.core.dtos.StoragePath;
import io.repsy.libs.storage.gateway.encryption.format.PathSegmentCipher;
import io.repsy.libs.storage.gateway.filesystem.services.FileSystemStorageStrategy;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

@DisplayName("Hashed names of long path segments")
class HashedNameTest {

  private static final String REPO = "repo";
  private static final byte[] CONTENT = {1, 2, 3};

  /** A Go module path of 512 characters in segments of 50 letters, as the protocol allows. */
  private static final String GO_MODULE = goModulePath();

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

  private static String goModulePath() {
    final var path = new StringBuilder("example.com");

    for (int i = 0; path.length() < 512; i++) {
      path.append(i % 51 == 0 ? '/' : 'a');
    }

    return path.toString();
  }

  /** Paths at the length limits of the protocols. */
  static Stream<String> protocolMaximums() {
    final var goVersion = "v1.0.0-" + "a".repeat(100 - "v1.0.0-".length());
    final var mavenVersion = "1".repeat(255 - "lib-".length() - ".pom".length());

    return Stream.of(
        GO_MODULE + "/@v/" + goVersion + ".zip",
        GO_MODULE + "/@v/" + goVersion + ".info",
        "g".repeat(255) + "/lib/1.0/lib-1.0.jar",
        "com/acme/" + "a".repeat(255) + "/1/a-1.pom",
        "com/acme/lib/" + mavenVersion + "/lib-" + mavenVersion + ".pom",
        "oci/manifests/" + "n".repeat(255) + "/" + "r".repeat(255),
        "charts/" + "n".repeat(240) + "-1.0.0.tgz");
  }

  private StoragePath path(final String relative) {
    return StoragePath.of(this.repoId, relative);
  }

  private void write(final String relative) {
    this.storage.write(REPO, this.path(relative), new ByteArrayInputStream(CONTENT));
  }

  private String storedName(final String relative) {
    final var stored = this.storage.storedPath(this.path(relative)).getPath();

    return stored.substring(stored.lastIndexOf('/') + 1);
  }

  private List<String> namesIn(final String directory) {
    return this.storage.listDirectoryContents(this.path(directory)).stream()
        .map(StorageItemInfo::getName)
        .toList();
  }

  private byte[] read(final String relative) throws IOException {
    try (InputStream in =
        this.storage.get(this.path(relative), REPO).orElseThrow().getInputStream()) {
      return in.readAllBytes();
    }
  }

  /** Every file and directory name under {@code root}, as the storage shows it. */
  private static List<String> rawNames(final Path root) throws IOException {
    if (!Files.exists(root)) {
      return List.of();
    }

    try (Stream<Path> walk = Files.walk(root)) {
      return walk.map(root::relativize).map(Path::toString).toList();
    }
  }

  /** The stored name of the trash of the repository (RPS-2979). */
  private String trashName() {
    final var trash = this.storage.storedPath(this.path(".repsy-trash")).getPath();
    return trash.substring(trash.lastIndexOf('/') + 1);
  }

  private List<Path> nameRecords() throws IOException {
    try (Stream<Path> walk = Files.walk(this.base.resolve("data"))) {
      return walk.filter(file -> PathSegmentCipher.isNameRecord(file.getFileName().toString()))
          .toList();
    }
  }

  @Test
  @DisplayName("A name of 175 bytes keeps its SIV name and one of 176 bytes is hashed")
  void segmentLengthBoundary() throws Exception {
    final var longest = "x".repeat(175);
    final var hashed = "x".repeat(176);
    this.write("dir/" + longest);
    this.write("dir/" + hashed);

    assertThat(this.storedName("dir/" + longest))
        .hasSize(PathSegmentCipher.MAX_SEGMENT_LENGTH)
        .doesNotStartWith(PathSegmentCipher.HASHED_NAME_PREFIX);
    assertThat(this.storedName("dir/" + hashed))
        .hasSize(PathSegmentCipher.HASHED_NAME_LENGTH)
        .startsWith(PathSegmentCipher.HASHED_NAME_PREFIX);
    assertThat(this.namesIn("dir")).containsExactly(longest, hashed);
    assertThat(this.read("dir/" + hashed)).isEqualTo(CONTENT);
    assertThat(this.nameRecords()).hasSize(1);
    assertThat(String.join("\n", rawNames(this.base.resolve("data")))).doesNotContain("xxxxxxxx");
  }

  @Test
  @DisplayName("A name that fills the SIV budget of its path keeps its SIV name, one byte more not")
  void pathBudgetBoundary() {
    // 175 bytes are stored in 255 characters; 92 bytes in 144: 255 + 1 + 144 = 400, the budget.
    final var parent = "p".repeat(175) + "/";

    assertThat(this.storedName(parent + "b".repeat(92)))
        .hasSize(144)
        .doesNotStartWith(PathSegmentCipher.HASHED_NAME_PREFIX);
    assertThat(this.storedName(parent + "b".repeat(93)))
        .hasSize(PathSegmentCipher.HASHED_NAME_LENGTH)
        .startsWith(PathSegmentCipher.HASHED_NAME_PREFIX);
    assertThat(255 + 1 + 144).isEqualTo(StoredPathMapper.SIV_PATH_BUDGET);
  }

  @Test
  @DisplayName("A short name stays SIV wherever it is: it is shorter than its hash")
  void shortNamesAreNeverHashed() {
    final var deep = "y".repeat(100) + "/" + "y".repeat(100) + "/" + "y".repeat(100) + "/";

    assertThat(this.storedName(deep + "z".repeat(17)))
        .hasSize(PathSegmentCipher.HASHED_NAME_LENGTH)
        .doesNotStartWith(PathSegmentCipher.HASHED_NAME_PREFIX);
    assertThat(this.storedName(deep + "z".repeat(18)))
        .startsWith(PathSegmentCipher.HASHED_NAME_PREFIX);
  }

  @ParameterizedTest
  @MethodSource("protocolMaximums")
  @DisplayName("A path at the limits of its protocol is stored, read and listed by its names")
  void protocolMaximumsAreStored(final String relative) throws Exception {
    final var stored = this.storage.storedPath(this.path(relative)).getPath();
    this.write(relative);

    assertThat(stored.length()).isLessThanOrEqualTo(StoredPathMapper.MAX_STORED_PATH_LENGTH);
    assertThat(stored.split("/"))
        .allSatisfy(
            segment ->
                assertThat(segment.length())
                    .isLessThanOrEqualTo(PathSegmentCipher.MAX_SEGMENT_LENGTH));
    assertThat(this.read(relative)).isEqualTo(CONTENT);

    final var segments = relative.split("/");
    final var directory = new ArrayList<String>();
    for (final var segment : segments) {
      final var expected = directory.size() == segments.length - 1 ? segment : segment + "/";
      assertThat(this.namesIn(String.join("/", directory))).containsExactly(expected);
      directory.add(segment);
    }

    assertThat(this.storage.listStorageItems(this.path("")))
        .filteredOn(item -> !item.isDirectory())
        .extracting(StorageItemInfo::getPath)
        .singleElement()
        .satisfies(path -> assertThat(path).endsWith(this.repoId + "/" + relative));
    assertThat(String.join("\n", rawNames(this.base.resolve("data"))))
        .doesNotContain("aaaaaaaa", "gggggggg", "nnnnnnnn", "rrrrrrrr", "11111111");
  }

  @Test
  @DisplayName("A tree listing and the stale files answer the names below a hashed directory")
  void listingsBelowHashedDirectories() {
    final var longDir = "d".repeat(300);
    this.write("top/" + longDir + "/f.txt");
    this.write("top/" + longDir + "/sub/" + "j".repeat(200) + ".jar");

    assertThat(this.namesIn("top")).containsExactly(longDir + "/");
    assertThat(this.namesIn("top/" + longDir)).containsExactly("sub/", "f.txt");
    assertThat(this.storage.listStorageItems(this.path("top")))
        .filteredOn(item -> !item.isDirectory())
        .extracting(StorageItemInfo::getName)
        .containsExactlyInAnyOrder("f.txt", "j".repeat(200) + ".jar");
    assertThat(
            this.storage.listStaleFiles(
                this.path("top/" + longDir + "/sub"), Instant.now().plusSeconds(60)))
        .singleElement()
        .satisfies(
            file -> {
              assertThat(file.name()).isEqualTo("j".repeat(200) + ".jar");
              assertThat(file.size()).isEqualTo(CONTENT.length);
            });
    assertThat(this.storage.calculatePathUsage(this.path("top"))).isEqualTo(2L * CONTENT.length);
  }

  @Test
  @DisplayName("A delete takes the name record with the object or the directory")
  void deleteTakesTheNameRecord() throws Exception {
    this.write("files/" + "f".repeat(300));
    this.write("dirs/" + "d".repeat(300) + "/inner.txt");
    assertThat(this.nameRecords()).hasSize(2);

    this.storage.delete(this.path("files/" + "f".repeat(300)));
    this.storage.delete(this.path("dirs/" + "d".repeat(300)));

    assertThat(this.namesIn("files")).isEmpty();
    assertThat(this.namesIn("dirs")).isEmpty();
    assertThat(this.storage.listTrash(this.path(""))).hasSize(2);
    assertThat(this.nameRecords())
        .hasSize(2)
        .allMatch(record -> record.getParent().getParent().getParent().endsWith(this.trashName()));
    assertThat(String.join("\n", rawNames(this.base.resolve("data"))))
        .doesNotContain("ffffffff", "dddddddd", "inner", "trash");
  }

  @Test
  @DisplayName("A rename to a long name writes its record, and one from a long name drops it")
  void renameKeepsTheRecords() {
    final var digest = "sha512:" + "e".repeat(250);
    this.write("blobs/upload-1");

    this.storage.renameObject(this.path("blobs/upload-1"), digest);
    assertThat(this.namesIn("blobs")).containsExactly(digest);

    this.storage.renameObject(this.path("blobs/" + digest), "short");
    assertThat(this.namesIn("blobs")).containsExactly("short");
    assertThat(this.storage.listStorageItems(this.path("blobs")))
        .filteredOn(item -> !item.isDirectory())
        .extracting(StorageItemInfo::getName)
        .containsExactly("short");
  }

  @Test
  @DisplayName("A directory with a long name is created with its record")
  void createDirectoryWritesTheRecord() throws Exception {
    final var name = "c".repeat(300);

    this.storage.createDirectory("sbom/" + this.repoId + "/" + name);

    assertThat(this.storage.listDirectoryContents(StoragePath.ofPath("sbom/" + this.repoId + "/")))
        .extracting(StorageItemInfo::getName)
        .containsExactly(name + "/");
    assertThat(this.nameRecords()).hasSize(1);
  }

  @Test
  @DisplayName("A hashed name whose record holds another name, or none, is left out")
  void recordsAreChecked() throws Exception {
    this.write("dir/" + "a".repeat(300));
    this.write("dir/" + "b".repeat(300));
    final var records = this.nameRecords();
    final var first = records.getFirst();
    final var second = records.getLast();

    Files.copy(second, first, StandardCopyOption.REPLACE_EXISTING);
    assertThat(this.namesIn("dir")).hasSize(1);

    Files.delete(first);
    Files.delete(second);
    assertThat(this.namesIn("dir")).isEmpty();
  }

  @Test
  @DisplayName("A key rotation keeps the hashed names")
  void rotationKeepsHashedNames() throws Exception {
    final var relative = "dir/" + "r".repeat(300);
    this.write(relative);
    final var before = this.storage.storedPath(this.path(relative)).getPath();

    this.keys.rotate(this.repoId);

    assertThat(this.storage.storedPath(this.path(relative)).getPath()).isEqualTo(before);
    assertThat(this.namesIn("dir")).containsExactly("r".repeat(300));
    assertThat(this.read(relative)).isEqualTo(CONTENT);
  }
}
