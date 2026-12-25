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

import io.repsy.libs.storage.core.dtos.StorageItemInfo;
import io.repsy.libs.storage.core.dtos.StoragePath;
import io.repsy.libs.storage.core.dtos.TrashCleanupResult;
import io.repsy.libs.storage.core.exceptions.InvalidStoragePathException;
import io.repsy.libs.storage.gateway.encryption.dtos.TrashEntry;
import io.repsy.libs.storage.gateway.filesystem.services.FileSystemStorageStrategy;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * RPS-2979: the trash of the encrypted storage lies inside the repository, under encrypted names,
 * so a delete leaves no repository type, date or time in plaintext in the storage.
 */
@DisplayName("Trash of the encrypted storage")
class EncryptedTrashTest {

  private static final String REPO = "repo";
  private static final String JAR = "com/acme/billing/1.0/billing-1.0.jar";
  private static final String POM = "com/acme/billing/1.0/billing-1.0.pom";
  private static final String LONG = "g/" + "n".repeat(300) + "/file.txt";

  /** A stored segment: a repository id, an AES-SIV name or a hashed name, or a name record. */
  private static final Pattern OPAQUE_SEGMENT = Pattern.compile("[A-Za-z0-9_~-]+(\\.name)?");

  @TempDir Path base;

  private final UUID repoId = UUID.randomUUID();
  private final InMemoryRepoKeyProvider keys = new InMemoryRepoKeyProvider();
  private Path data;
  private Path legacyTrash;
  private FileSystemStorageStrategy files;

  @BeforeEach
  void setUp() {
    this.data = this.base.resolve("data");
    this.legacyTrash = this.data.resolve("trash");
    this.files =
        new FileSystemStorageStrategy(
            this.data.toString(), this.legacyTrash.toString(), Duration.ZERO);
  }

  private EncryptedStorageStrategy storage(final Duration retention) {
    return new EncryptedStorageStrategy(this.files, this.keys, retention);
  }

  private StoragePath path(final String relative) {
    return StoragePath.of(this.repoId, relative);
  }

  private static void write(
      final EncryptedStorageStrategy storage, final StoragePath path, final String content) {
    storage.write(REPO, path, new ByteArrayInputStream(content.getBytes(StandardCharsets.UTF_8)));
  }

  private static String read(final EncryptedStorageStrategy storage, final StoragePath path)
      throws IOException {
    try (var in = storage.get(path, REPO).orElseThrow().getInputStream()) {
      return new String(in.readAllBytes(), StandardCharsets.UTF_8);
    }
  }

  private List<String> rawKeys() throws IOException {
    try (Stream<Path> walk = Files.walk(this.data)) {
      return walk.filter(Files::isRegularFile)
          .map(this.data::relativize)
          .map(Path::toString)
          .toList();
    }
  }

  private List<String> names(final EncryptedStorageStrategy storage, final String directory) {
    return storage.listDirectoryContents(this.path(directory)).stream()
        .map(StorageItemInfo::getName)
        .toList();
  }

  @Test
  @DisplayName("a deleted object is stored under opaque names only, beside the live ones")
  void deletedObjectsHaveOpaqueNames() throws IOException {
    final var storage = this.storage(Duration.ofDays(7));
    write(storage, this.path(JAR), "jar");
    write(storage, this.path(POM), "pom");
    write(storage, this.path(LONG), "long");

    storage.delete(this.path(POM));
    storage.delete(this.path("g"));

    final var keys = this.rawKeys();
    assertThat(keys).hasSize(4).allMatch(key -> key.startsWith(this.repoId + "/"));
    assertThat(keys)
        .allSatisfy(
            key ->
                assertThat(Stream.of(key.split("/")).skip(1))
                    .allMatch(segment -> OPAQUE_SEGMENT.matcher(segment).matches()));
    assertThat(String.join("\n", keys))
        .doesNotContain("trash", LocalDate.now().toString(), "billing", "acme");
    assertThat(this.legacyTrash).doesNotExist();
  }

  @Test
  @DisplayName("the listings and the usage leave the trash out, and its paths are refused")
  void trashIsHidden() {
    final var storage = this.storage(Duration.ofDays(7));
    write(storage, this.path(JAR), "jar");
    write(storage, this.path("other.txt"), "other");
    storage.delete(this.path("com"));

    assertThat(this.names(storage, "")).containsExactly("other.txt");
    assertThat(storage.listStorageItems(this.path("")))
        .extracting(StorageItemInfo::getPath)
        .allMatch(path -> !path.contains(StoredPathMapper.TRASH_NAME))
        .isNotEmpty();
    assertThat(storage.calculatePathUsage(this.path(""))).isEqualTo(5);
    assertThat(storage.get(this.path(JAR), REPO)).isEmpty();
    assertThatThrownBy(() -> write(storage, this.path(".repsy-trash/x"), "x"))
        .isInstanceOf(InvalidStoragePathException.class);
    assertThatThrownBy(() -> storage.listDirectoryContents(this.path(".repsy-trash/")))
        .isInstanceOf(InvalidStoragePathException.class);
  }

  @Test
  @DisplayName("an entry names its deletion time, and a restore brings back what it holds")
  void restoreBringsBack() throws IOException {
    final var storage = this.storage(Duration.ofDays(7));
    write(storage, this.path(JAR), "jar");
    write(storage, this.path(POM), "pom");
    write(storage, this.path(LONG), "long");
    final var before = Instant.now().minusSeconds(1);

    storage.delete(this.path("com/acme/billing/1.0"));
    storage.delete(this.path(LONG));

    final List<TrashEntry> entries = storage.listTrash(this.path(""));
    assertThat(entries).hasSize(2);
    assertThat(entries).allMatch(entry -> entry.deletedAt().isAfter(before));

    for (final var entry : entries) {
      assertThat(storage.restore(this.path("whatever"), entry.id())).isTrue();
    }

    assertThat(read(storage, this.path(JAR))).isEqualTo("jar");
    assertThat(read(storage, this.path(POM))).isEqualTo("pom");
    assertThat(read(storage, this.path(LONG))).isEqualTo("long");
    assertThat(this.names(storage, "g")).hasSize(1);
    assertThat(storage.listTrash(this.path(""))).isEmpty();
    assertThat(storage.restore(this.path(""), entries.getFirst().id())).isFalse();
  }

  @Test
  @DisplayName("a restore replaces the object written since the delete")
  void restoreReplaces() throws IOException {
    final var storage = this.storage(Duration.ofDays(7));
    write(storage, this.path(JAR), "old");
    storage.delete(this.path(JAR));
    write(storage, this.path(JAR), "new");

    storage.restore(this.path(""), storage.listTrash(this.path("")).getFirst().id());

    assertThat(read(storage, this.path(JAR))).isEqualTo("old");
  }

  @Test
  @DisplayName("the purge erases the expired entries only, and the old plaintext trash too")
  void purgeErasesExpired() throws Exception {
    final var keeping = this.storage(Duration.ofDays(7));
    write(keeping, this.path(JAR), "jar");
    keeping.delete(this.path(JAR));
    final var legacy = this.legacyTrash.resolve("2020-01-01/2020-01-01T00:00:00Z/x");
    Files.createDirectories(legacy.getParent());
    Files.writeString(legacy, "old");

    final var kept = keeping.clearTrash().get();

    assertThat(kept.filesDeleted()).isEqualTo(1);
    assertThat(legacy).doesNotExist();
    assertThat(keeping.listTrash(this.path(""))).hasSize(1);

    final var expired = this.storage(Duration.ZERO).clearTrash().get();

    assertThat(expired.filesDeleted()).isEqualTo(1);
    assertThat(expired.bytesFreed()).isPositive();
    assertThat(keeping.listTrash(this.path(""))).isEmpty();
  }

  @Test
  @DisplayName("the purge looks only into repositories with a key, and creates none")
  void purgeSkipsRepositoriesWithoutKey() throws Exception {
    final var stranger = UUID.randomUUID();
    final var strangerFile = this.data.resolve(stranger + "/x");
    Files.createDirectories(strangerFile.getParent());
    Files.writeString(strangerFile, "x");
    Files.createDirectories(this.data.resolve("sbom/" + UUID.randomUUID()));

    assertThat(this.storage(Duration.ZERO).clearTrash().get()).isEqualTo(TrashCleanupResult.EMPTY);
    assertThat(strangerFile).exists();
    assertThat(this.keys.hasKey(stranger)).isFalse();
  }

  @Test
  @DisplayName("a repository whose key cannot be read does not stop the purge of the others")
  void purgeGoesOnPastABrokenKey() throws Exception {
    final var broken = UUID.randomUUID();
    Files.createDirectories(this.data.resolve(broken.toString()));
    final var keeping = this.storage(Duration.ofDays(7));
    write(keeping, this.path(JAR), "jar");
    keeping.delete(this.path(JAR));
    this.keys.breakKey(broken);

    final var purged = this.storage(Duration.ZERO).clearTrash();

    assertThat(purged.get().filesDeleted()).isEqualTo(1);
    assertThat(keeping.listTrash(this.path(""))).isEmpty();
  }

  @Test
  @DisplayName("a whole repository moves into one entry and comes back from it")
  void wholeRepository() throws IOException {
    final var storage = this.storage(Duration.ofDays(7));
    write(storage, this.path(JAR), "jar");
    write(storage, this.path(POM), "pom");
    write(storage, this.path(LONG), "long");
    storage.delete(this.path(POM));
    final var pomEntry = storage.listTrash(this.path("")).getFirst().id();

    storage.delete(this.path(""));

    assertThat(this.names(storage, "")).isEmpty();
    final var entries = storage.listTrash(this.path(""));
    assertThat(entries).hasSize(2);
    // Both deletes may fall in the same millisecond, so the entry is found by its id, not its
    // order.
    final var repoEntry =
        entries.stream().map(TrashEntry::id).filter(id -> !id.equals(pomEntry)).findFirst();
    assertThat(repoEntry).isPresent();

    storage.restore(this.path(""), repoEntry.orElseThrow());

    assertThat(read(storage, this.path(JAR))).isEqualTo("jar");
    assertThat(read(storage, this.path(LONG))).isEqualTo("long");
  }

  @Test
  @DisplayName("a direct path is trashed and purged in the repository it names")
  void directPath() throws Exception {
    final var storage = this.storage(Duration.ZERO);
    final var sbom = StoragePath.ofPath("sbom/" + this.repoId + "/a/sbom.json");
    write(storage, sbom, "sbom");
    write(storage, this.path(JAR), "jar");

    storage.delete(StoragePath.ofPath("sbom/" + this.repoId));

    assertThat(storage.listTrash(sbom)).hasSize(1);
    assertThat(String.join("\n", this.rawKeys())).doesNotContain("sbom.json");
    assertThat(storage.clearTrash().get().filesDeleted()).isEqualTo(1);
    assertThat(storage.listTrash(sbom)).isEmpty();
    assertThat(read(storage, this.path(JAR))).isEqualTo("jar");
  }

  @Test
  @DisplayName("a rekey moves the trash to the new names: purge and restore work with the new key")
  void rekeyMovesTheTrash() throws Exception {
    final var storage = this.storage(Duration.ofDays(7));
    write(storage, this.path(JAR), "jar");
    write(storage, this.path(POM), "pom");
    storage.delete(this.path(JAR));
    final var oldKey = this.keys.getCurrentKey(this.repoId);
    this.keys.beginRekey(this.repoId);

    storage.delete(this.path(POM));
    assertThat(storage.listTrash(this.path(""))).as("the POM has only its old name").hasSize(2);

    while (storage.moveToCurrentNames(REPO, this.path(""), () -> false, () -> {}) > 0) {
      // until a pass moves nothing
    }
    storage.deletePreviousNames(this.path(""));
    this.keys.endRekey(this.repoId);
    this.keys.forget(oldKey.keyId());
    storage.evictKey(oldKey.keyId());

    final var entries = storage.listTrash(this.path(""));
    assertThat(entries).hasSizeGreaterThanOrEqualTo(2);
    entries.forEach(entry -> storage.restore(this.path(""), entry.id()));
    assertThat(read(storage, this.path(JAR))).isEqualTo("jar");
    assertThat(read(storage, this.path(POM))).isEqualTo("pom");

    storage.delete(this.path("com"));
    assertThat(this.storage(Duration.ZERO).clearTrash().get().filesDeleted()).isEqualTo(2);
    assertThat(this.rawKeys()).isEmpty();
  }

  @Test
  @DisplayName("erasing a repository removes it and its trash for good")
  void eraseRepository() throws IOException {
    final var storage = this.storage(Duration.ofDays(7));
    write(storage, this.path(JAR), "jar");
    write(storage, this.path(POM), "pom");
    storage.delete(this.path(POM));

    assertThat(storage.eraseRepository(this.path("")).filesDeleted()).isEqualTo(2);
    assertThat(this.rawKeys()).isEmpty();
  }

  @Test
  @DisplayName("a wrapped strategy that cannot move keeps the deleted objects in its own trash")
  void fallsBackToTheWrappedTrash() throws Exception {
    final var plain =
        new FileSystemStorageStrategy(
            this.data.toString(), this.legacyTrash.toString(), Duration.ZERO) {
          @Override
          public boolean canMoveAndErase() {
            return false;
          }
        };
    final var storage = new EncryptedStorageStrategy(plain, this.keys);
    write(storage, this.path(JAR), "jar");

    storage.delete(this.path(JAR));

    assertThat(this.legacyTrash).isDirectory();
    assertThat(storage.eraseRepository(this.path("")).filesDeleted()).isZero();
    assertThat(storage.clearTrash().get().filesDeleted()).isEqualTo(1);
    assertThatThrownBy(() -> storage.listTrash(this.path("")))
        .isInstanceOf(UnsupportedOperationException.class);
  }

  @Test
  @DisplayName("an entry name holds the deletion time; anything else is not an entry")
  void entryNames() {
    final var now = Instant.ofEpochMilli(1_766_584_800_000L);
    final var id = EncryptedTrash.newEntryId(now);

    assertThat(EncryptedTrash.parseEntry(id)).contains(new TrashEntry(id, now));
    assertThat(EncryptedTrash.parseEntry("x-1")).isEmpty();
    assertThat(EncryptedTrash.parseEntry("-1")).isEmpty();
    assertThat(EncryptedTrash.parseEntry("1766584800000")).isEmpty();
  }
}
