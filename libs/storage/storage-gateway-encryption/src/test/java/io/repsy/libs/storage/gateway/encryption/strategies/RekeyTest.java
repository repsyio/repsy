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

import io.repsy.core.error_handling.exceptions.ItemNotFoundException;
import io.repsy.libs.storage.core.dtos.StorageItemInfo;
import io.repsy.libs.storage.core.dtos.StoragePath;
import io.repsy.libs.storage.gateway.encryption.dtos.RepoKey;
import io.repsy.libs.storage.gateway.encryption.format.ObjectHeader;
import io.repsy.libs.storage.gateway.filesystem.services.FileSystemStorageStrategy;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * RPS-2952: a rekey gives the repository a new key, and its objects new names. While it runs every
 * object is found under either name; {@link EncryptedStorageStrategy#moveToCurrentNames} moves
 * them, their content encrypted again with the new key.
 */
@DisplayName("Rekey of a repository")
class RekeyTest {

  private static final String REPO = "repo";
  private static final String LONG_NAME = "n".repeat(300);
  private static final List<String> PATHS =
      List.of("a/1.0/a-1.0.jar", "a/1.0/a-1.0.pom", "a/maven-metadata.xml", "b/b.txt", "c");

  @TempDir Path base;

  private final UUID repoId = UUID.randomUUID();
  private final InMemoryRepoKeyProvider keys = new InMemoryRepoKeyProvider();
  private EncryptedStorageStrategy storage;
  private RepoKey oldKey;

  @BeforeEach
  void setUp() {
    final var files =
        new FileSystemStorageStrategy(
            this.base.toString(), this.base.resolve("trash").toString(), Duration.ZERO);
    this.storage = new EncryptedStorageStrategy(files, this.keys);
    this.oldKey = this.keys.getCurrentKey(this.repoId);
  }

  private StoragePath path(final String relative) {
    return StoragePath.of(this.repoId, relative);
  }

  private StoragePath root() {
    return this.path("");
  }

  private void write(final String relative, final String content) {
    this.storage.write(
        REPO,
        this.path(relative),
        new ByteArrayInputStream(content.getBytes(StandardCharsets.UTF_8)));
  }

  private String read(final String relative) throws IOException {
    try (var in = this.storage.get(this.path(relative), REPO).orElseThrow().getInputStream()) {
      return new String(in.readAllBytes(), StandardCharsets.UTF_8);
    }
  }

  /** Where the object is stored under the names of the path key in use now. */
  private Path stored(final String relative) {
    return this.base.resolve(this.storage.storedPath(this.path(relative)).getPath());
  }

  private UUID headerKeyId(final Path file) throws IOException {
    return ObjectHeader.parse(Files.readAllBytes(file)).keyId();
  }

  private List<String> names(final String directory) {
    return this.storage.listDirectoryContents(this.path(directory)).stream()
        .map(StorageItemInfo::getName)
        .toList();
  }

  private long moveAll() {
    return this.storage.moveToCurrentNames(REPO, this.root(), () -> false, () -> {});
  }

  private void writeAll() {
    for (final var relative : PATHS) {
      this.write(relative, "content of " + relative);
    }
  }

  @Test
  @DisplayName("every object is moved to its new name and encrypted with the new key")
  void movesEveryObject() throws IOException {
    this.writeAll();
    final var oldFiles = PATHS.stream().map(this::stored).toList();
    final var newKey = this.keys.beginRekey(this.repoId);

    assertThat(this.moveAll()).isEqualTo(PATHS.size());
    assertThat(this.moveAll()).isZero();

    for (int i = 0; i < PATHS.size(); i++) {
      assertThat(this.read(PATHS.get(i))).isEqualTo("content of " + PATHS.get(i));
      assertThat(this.headerKeyId(this.stored(PATHS.get(i)))).isEqualTo(newKey.keyId());
      assertThat(oldFiles.get(i)).doesNotExist();
    }

    this.storage.deletePreviousNames(this.root());
    this.keys.endRekey(this.repoId);
    this.keys.forget(this.oldKey.keyId());
    this.storage.evictKey(this.oldKey.keyId());

    assertThat(this.names("")).containsExactly("a/", "b/", "c");
    assertThat(this.names("a")).containsExactly("1.0/", "maven-metadata.xml");
    assertThat(this.read("a/1.0/a-1.0.jar")).isEqualTo("content of a/1.0/a-1.0.jar");
  }

  @Test
  @DisplayName("a stopped pass leaves a repository whose objects are all read and listed once")
  void stoppedPassKeepsReadsWorking() throws IOException {
    this.writeAll();
    this.keys.beginRekey(this.repoId);
    final var moved = new AtomicInteger();

    final long first =
        this.storage.moveToCurrentNames(
            REPO, this.root(), () -> moved.get() >= 2, moved::incrementAndGet);

    assertThat(first).isEqualTo(2);

    for (final var relative : PATHS) {
      assertThat(this.read(relative)).isEqualTo("content of " + relative);
    }

    assertThat(this.names("")).containsExactly("a/", "b/", "c");
    assertThat(this.names("a/1.0")).containsExactly("a-1.0.jar", "a-1.0.pom");
    assertThat(this.storage.listStorageItems(this.root()))
        .filteredOn(item -> !item.isDirectory())
        .hasSize(PATHS.size());
    assertThat(this.storage.calculatePathUsage(this.path("a/1.0")))
        .isEqualTo(("content of a/1.0/a-1.0.jar".length() + "content of a/1.0/a-1.0.pom".length()));
    assertThat(this.storage.listStaleFiles(this.path("a/1.0"), Instant.now().plusSeconds(60)))
        .hasSize(2);

    assertThat(this.moveAll()).isEqualTo(PATHS.size() - 2L);

    for (final var relative : PATHS) {
      assertThat(this.read(relative)).isEqualTo("content of " + relative);
    }
  }

  @Test
  @DisplayName("a write during the rekey takes the new name and is not overwritten by the move")
  void writeDuringRekeyWins() throws IOException {
    this.write("f", "old");
    final var previous = this.stored("f");
    this.keys.beginRekey(this.repoId);

    this.write("f", "new");

    assertThat(previous).doesNotExist();
    assertThat(this.read("f")).isEqualTo("new");
    assertThat(this.moveAll()).isZero();
    assertThat(this.read("f")).isEqualTo("new");
  }

  @Test
  @DisplayName("an object under both names keeps its new content and loses its previous name")
  void moveKeepsTheNewName() throws IOException {
    this.write("f", "old");
    final var previous = this.stored("f");
    this.keys.beginRekey(this.repoId);
    Files.createDirectories(this.stored("f").getParent());
    Files.copy(previous, this.base.resolve("copy"));
    this.write("f", "new");
    Files.copy(this.base.resolve("copy"), previous);

    assertThat(this.moveAll()).isEqualTo(1);
    assertThat(previous).doesNotExist();
    assertThat(this.read("f")).isEqualTo("new");
  }

  @Test
  @DisplayName("a delete during the rekey deletes the object under both names")
  void deleteDuringRekey() {
    this.write("d/x", "x");
    this.keys.beginRekey(this.repoId);
    this.write("d/y", "y");

    this.storage.delete(this.path("d"));

    assertThat(this.storage.get(this.path("d/x"), REPO)).isEmpty();
    assertThat(this.storage.get(this.path("d/y"), REPO)).isEmpty();
    assertThat(this.names("")).isEmpty();
    assertThat(this.storage.listTrash(this.path("")))
        .as("d/x by its old name, d/y by its new")
        .hasSize(2);
    assertThat(this.moveAll()).as("the trash entry under the old names").isEqualTo(1);
    assertThat(this.moveAll()).isZero();
    assertThat(this.storage.listTrash(this.path(""))).hasSize(2);
  }

  @Test
  @DisplayName("an append during the rekey reads the previous name and writes the new one")
  void appendDuringRekey() throws IOException {
    this.write("log", "one,");
    final var previous = this.stored("log");
    this.keys.beginRekey(this.repoId);

    final var usages =
        this.storage.append(REPO, this.path("log"), "two".getBytes(StandardCharsets.UTF_8));

    assertThat(usages.getDiskUsage()).isEqualTo(3);
    assertThat(previous).doesNotExist();
    assertThat(this.read("log")).isEqualTo("one,two");
    assertThat(this.storage.getFileUsage(this.path("log"), REPO)).isEqualTo(7);
  }

  @Test
  @DisplayName("a rename during the rekey moves the object first")
  void renameDuringRekey() throws IOException {
    this.write("blobs/upload", "layer");
    this.keys.beginRekey(this.repoId);

    this.storage.renameObject(this.path("blobs/upload"), "sha256-abc");

    assertThat(this.read("blobs/sha256-abc")).isEqualTo("layer");
    assertThat(this.storage.get(this.path("blobs/upload"), REPO)).isEmpty();
    assertThat(this.moveAll()).isZero();
  }

  @Test
  @DisplayName("hashed names and their name records move too")
  void hashedNamesMove() throws IOException {
    this.write(LONG_NAME + "/f", "long");
    this.keys.beginRekey(this.repoId);

    assertThat(this.names("")).containsExactly(LONG_NAME + "/");
    assertThat(this.moveAll()).isEqualTo(1);
    this.storage.deletePreviousNames(this.root());
    this.keys.endRekey(this.repoId);

    assertThat(this.read(LONG_NAME + "/f")).isEqualTo("long");
    assertThat(this.names("")).containsExactly(LONG_NAME + "/");
  }

  @Test
  @DisplayName("the direct paths of a repository move too")
  void directPathsMove() throws IOException {
    final var sbom = StoragePath.ofPath("sbom/" + this.repoId + "/a/1.0/sbom.json.gz");
    this.storage.write(REPO, sbom, new ByteArrayInputStream("sbom".getBytes()));
    this.keys.beginRekey(this.repoId);

    final var root = StoragePath.ofPath("sbom/" + this.repoId + "/");

    assertThat(this.storage.moveToCurrentNames(REPO, root, () -> false, () -> {})).isEqualTo(1);
    try (var in = this.storage.get(sbom, REPO).orElseThrow().getInputStream()) {
      assertThat(in.readAllBytes()).isEqualTo("sbom".getBytes());
    }
  }

  @Test
  @DisplayName("once the moves are done, the empty directories of the previous names go")
  void previousDirectoriesAreDeleted() throws IOException {
    this.writeAll();
    this.keys.beginRekey(this.repoId);
    this.moveAll();

    final var repoDirectory = this.base.resolve(this.repoId.toString());
    final long before;
    try (var listing = Files.list(repoDirectory)) {
      before = listing.count();
    }

    this.storage.deletePreviousNames(this.root());

    try (var listing = Files.list(repoDirectory)) {
      assertThat(listing.count()).isEqualTo(before - 2);
    }
  }

  @Test
  @DisplayName("a repository that is not rekeyed has nothing to move")
  void notRekeyedMovesNothing() {
    this.writeAll();

    assertThat(this.moveAll()).isZero();
    this.storage.deletePreviousNames(this.root());
    assertThat(this.names("")).containsExactly("a/", "b/", "c");
  }

  @Test
  @DisplayName("a directory missing under both names is not found")
  void missingDirectoryIsNotFound() {
    this.write("x", "x");
    this.keys.beginRekey(this.repoId);

    assertThatThrownBy(() -> this.names("nothing")).isInstanceOf(ItemNotFoundException.class);
    assertThat(this.storage.listStorageItems(this.path("nothing/"))).isEmpty();
  }

  @Test
  @DisplayName("a delete waits for a write of the same repository to end")
  void deleteWaitsForWrite() throws Exception {
    this.keys.beginRekey(this.repoId);
    final var locks = new RekeyLocks();
    final var deleted = new CountDownLatch(1);
    final ExecutorService executor = Executors.newSingleThreadExecutor();

    try {
      try (var _ = locks.lockObject(this.repoId, "p")) {
        executor.execute(
            () -> {
              try (var _ = locks.lockRepo(this.repoId)) {
                deleted.countDown();
              }
            });

        assertThat(deleted.await(200, TimeUnit.MILLISECONDS)).isFalse();
        assertThat(locks.lockedPaths()).isEqualTo(1);
      }

      assertThat(deleted.await(10, TimeUnit.SECONDS)).isTrue();
      assertThat(locks.lockedPaths()).isZero();
    } finally {
      executor.shutdownNow();
    }
  }

  @Test
  @DisplayName("two callers of the same path share one lock, released by the last")
  void pathLockIsShared() {
    final var locks = new RekeyLocks();

    try (var _ = locks.lockObject(this.repoId, "p")) {
      try (var _ = locks.lockObject(this.repoId, "p")) {
        assertThat(locks.lockedPaths()).isEqualTo(1);
      }

      assertThat(locks.lockedPaths()).isEqualTo(1);
    }

    assertThat(locks.lockedPaths()).isZero();
  }
}
