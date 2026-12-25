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
import io.repsy.libs.storage.gateway.encryption.exceptions.EncryptedObjectException;
import io.repsy.libs.storage.gateway.encryption.format.EncryptionAlgorithm;
import io.repsy.libs.storage.gateway.encryption.format.ObjectHeader;
import io.repsy.libs.storage.gateway.filesystem.services.FileSystemStorageStrategy;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.Random;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.core.io.Resource;

class EncryptedStorageStrategyTest {

  private static final int MIB = 1 << 20;
  private static final String REPO = "repo";

  @TempDir Path base;

  private final UUID repoId = UUID.randomUUID();
  private final InMemoryRepoKeyProvider keys = new InMemoryRepoKeyProvider();
  private FileSystemStorageStrategy files;
  private EncryptedStorageStrategy storage;

  @BeforeEach
  void setUp() {
    this.files =
        new FileSystemStorageStrategy(
            this.base.toString(), this.base.resolve("trash").toString(), Duration.ZERO);
    this.storage = new EncryptedStorageStrategy(this.files, this.keys);
  }

  private StoragePath path(final String relative) {
    return StoragePath.of(this.repoId, relative);
  }

  /** Where the object at {@code relative} is on disk: under its encrypted path. */
  private Path stored(final String relative) {
    return this.base.resolve(this.storage.storedPath(this.path(relative)).getPath());
  }

  private static byte[] random(final int size) {
    final var bytes = new byte[size];
    new Random(size).nextBytes(bytes);
    return bytes;
  }

  private byte[] read(final String relative) throws IOException {
    try (var in = this.storage.get(this.path(relative), REPO).orElseThrow().getInputStream()) {
      return in.readAllBytes();
    }
  }

  @ParameterizedTest
  @ValueSource(ints = {0, 1, 4096, MIB - 57, MIB - 56, MIB - 55, 2 * MIB + 13})
  @DisplayName("Content reads back as written, and only ciphertext is stored")
  void roundTrips(final int size) throws IOException {
    final var content = random(size);

    final var usages =
        this.storage.write(REPO, this.path("a/b.jar"), new ByteArrayInputStream(content));

    assertThat(usages.getDiskUsage()).isEqualTo(size);
    assertThat(this.read("a/b.jar")).isEqualTo(content);
    assertThat(this.storage.get(this.path("a/b.jar"), REPO).orElseThrow().contentLength())
        .isEqualTo(size);

    final var storedBytes = Files.readAllBytes(this.stored("a/b.jar"));
    assertThat(storedBytes).hasSize((int) EncryptionAlgorithm.objectSize(size));
    assertThat(new String(storedBytes, 0, 4, StandardCharsets.US_ASCII)).isEqualTo("RPSE");
    assertThat(ObjectHeader.parse(storedBytes).keyId())
        .isEqualTo(this.keys.getCurrentKey(this.repoId).keyId());

    if (size >= 64) {
      assertThat(indexOf(storedBytes, Arrays.copyOf(content, 64))).isNegative();
    }
  }

  @Test
  @DisplayName("A replacing write answers the plaintext difference as usage")
  void replacingWriteAnswersPlaintextDifference() {
    this.storage.write(REPO, this.path("f"), new ByteArrayInputStream(random(1000)));

    final var usages =
        this.storage.write(REPO, this.path("f"), new ByteArrayInputStream(random(300)));

    assertThat(usages.getDiskUsage()).isEqualTo(-700);
    assertThat(this.storage.getFileUsage(this.path("f"), REPO)).isEqualTo(300);
    assertThat(this.storage.getUsages(this.path("f"), REPO, 1000).getDiskUsage()).isEqualTo(700);
    assertThat(this.storage.getUsages(this.path("missing"), REPO, 5).getDiskUsage()).isEqualTo(5);
    assertThat(this.storage.getFileUsage(this.path("missing"), REPO)).isZero();
  }

  @Test
  @DisplayName("A range read skips to its segment and answers the plaintext bytes of the range")
  void rangeReadsAnswerThePlaintextSlice() throws IOException {
    final var content = random(3 * MIB + 77);
    this.storage.write(REPO, this.path("big"), new ByteArrayInputStream(content));

    for (final long start : new long[] {0, 5, MIB - 57, MIB - 56, 2 * MIB + 1, 3 * MIB + 70}) {
      try (var in = this.storage.get(this.path("big"), REPO).orElseThrow().getInputStream()) {
        assertThat(in.skip(start)).isEqualTo(start);
        final var slice = in.readNBytes(100);
        final int end = (int) Math.min(content.length, start + 100);

        assertThat(slice).isEqualTo(Arrays.copyOfRange(content, (int) start, end));
      }
    }

    try (var in = this.storage.get(this.path("big"), REPO).orElseThrow().getInputStream()) {
      assertThat(in.skip(10L * MIB)).isEqualTo(content.length);
      assertThat(in.read()).isEqualTo(-1);
      assertThat(in.skip(0)).isZero();
      assertThat(in.skip(5)).isZero();
    }
  }

  @Test
  @DisplayName("A changed byte anywhere in the stored object fails the read")
  void tamperedObjectFailsTheRead() throws IOException {
    this.storage.write(REPO, this.path("t"), new ByteArrayInputStream(random(2 * MIB)));
    final var file = this.stored("t");

    for (final long offset : new long[] {10, ObjectHeader.LENGTH + 5, MIB + 100, 2 * MIB + 40}) {
      final var original = Files.readAllBytes(file);
      final var changed = original.clone();
      changed[(int) offset] ^= 1;
      Files.write(file, changed);

      assertThatThrownBy(() -> this.read("t")).isInstanceOf(IOException.class);

      Files.write(file, original);
    }

    assertThat(this.read("t")).hasSize(2 * MIB);
  }

  @Test
  @DisplayName("A truncated object fails the read")
  void truncatedObjectFailsTheRead() throws IOException {
    this.storage.write(REPO, this.path("t"), new ByteArrayInputStream(random(MIB + 500)));
    final var file = this.stored("t");

    try (var channel = FileChannel.open(file, StandardOpenOption.WRITE)) {
      channel.truncate(EncryptionAlgorithm.objectSize(MIB - 56));
    }

    assertThatThrownBy(() -> this.read("t")).isInstanceOf(IOException.class);
  }

  @Test
  @DisplayName("A stored object that is not encrypted is not served")
  void plaintextObjectIsNotServed() throws IOException {
    Files.createDirectories(this.stored("p").getParent());
    Files.writeString(this.stored("p"), "plain content of a file written before encryption");

    assertThatThrownBy(() -> this.read("p"))
        .isInstanceOf(EncryptedObjectException.class)
        .hasMessageContaining("not encrypted");
  }

  @Test
  @DisplayName("An object whose key was deleted cannot be read")
  void objectOfDeletedKeyCannotBeRead() {
    this.storage.write(REPO, this.path("k"), new ByteArrayInputStream(random(10)));

    this.keys.forget(this.keys.getCurrentKey(this.repoId).keyId());

    assertThatThrownBy(() -> this.read("k"))
        .isInstanceOf(EncryptedObjectException.class)
        .hasMessageContaining("does not exist");
  }

  @Test
  @DisplayName("Objects stay readable with the key they were written with after the key changes")
  void objectsKeepTheirKey() throws IOException {
    final var before = random(100);
    this.storage.write(REPO, this.path("old"), new ByteArrayInputStream(before));

    this.keys.rotate(this.repoId);
    final var after = random(200);
    this.storage.write(REPO, this.path("new"), new ByteArrayInputStream(after));

    assertThat(this.read("old")).isEqualTo(before);
    assertThat(this.read("new")).isEqualTo(after);
  }

  @Test
  @DisplayName("Appends add up to the content and answer the appended bytes as usage")
  void appendsAddUp() throws IOException {
    final var first = random(MIB + 3);
    final var second = random(17);
    final var third = random(2 * MIB);

    assertThat(this.storage.append(REPO, this.path("u"), first).getDiskUsage())
        .isEqualTo(first.length);
    assertThat(this.storage.append(REPO, this.path("u"), second).getDiskUsage())
        .isEqualTo(second.length);
    assertThat(
            this.storage
                .appendStream(REPO, this.path("u"), new ByteArrayInputStream(third))
                .getDiskUsage())
        .isEqualTo(third.length);

    final var expected = new byte[first.length + second.length + third.length];
    System.arraycopy(first, 0, expected, 0, first.length);
    System.arraycopy(second, 0, expected, first.length, second.length);
    System.arraycopy(third, 0, expected, first.length + second.length, third.length);

    assertThat(this.read("u")).isEqualTo(expected);
  }

  @Test
  @DisplayName("An append whose stream fails part-way leaves the object as it was")
  void failedAppendLeavesTheObject() throws IOException {
    final var content = random(5000);
    this.storage.write(REPO, this.path("u"), new ByteArrayInputStream(content));

    final InputStream failing =
        new InputStream() {
          private int left = 100_000;

          @Override
          public int read() throws IOException {
            if (this.left == 0) {
              throw new IOException("connection reset");
            }
            this.left--;
            return 7;
          }
        };

    assertThatThrownBy(() -> this.storage.appendStream(REPO, this.path("u"), failing))
        .hasRootCauseMessage("connection reset");
    assertThat(this.read("u")).isEqualTo(content);
  }

  @Test
  @DisplayName("Listings, stale files and path usages count plaintext bytes")
  void listingsCountPlaintext() {
    this.storage.write(REPO, this.path("dir/a"), new ByteArrayInputStream(random(10)));
    this.storage.write(REPO, this.path("dir/b"), new ByteArrayInputStream(random(MIB + 1)));
    this.storage.write(REPO, this.path("dir-sibling/c"), new ByteArrayInputStream(random(5)));

    assertThat(this.storage.listDirectoryContents(this.path("dir")))
        .extracting(StorageItemInfo::getName, StorageItemInfo::getSize)
        .containsExactly(
            org.assertj.core.groups.Tuple.tuple("a", 10L),
            org.assertj.core.groups.Tuple.tuple("b", (long) MIB + 1));
    assertThat(this.storage.listDirectoryContents(this.path("")))
        .filteredOn(StorageItemInfo::isDirectory)
        .extracting(StorageItemInfo::getName)
        .containsExactly("dir-sibling/", "dir/");
    assertThat(this.storage.listStorageItems(this.path("dir")))
        .filteredOn(item -> !item.isDirectory())
        .extracting(StorageItemInfo::getSize)
        .containsExactlyInAnyOrder(10L, (long) MIB + 1);
    assertThat(this.storage.listStaleFiles(this.path("dir"), Instant.now().plusSeconds(60)))
        .extracting(file -> file.size())
        .containsExactlyInAnyOrder(10L, (long) MIB + 1);

    assertThat(this.storage.calculatePathUsage(this.path("dir"))).isEqualTo(MIB + 11);
    assertThat(this.storage.calculatePathUsage(this.path("dir/a"))).isEqualTo(10);
    assertThat(this.storage.calculatePathUsage(this.path(""))).isEqualTo(MIB + 16);
    assertThat(this.storage.calculatePathUsage(this.path("nothing"))).isZero();
  }

  @Test
  @DisplayName("A rename keeps the content, and a dropped duplicate frees its plaintext bytes")
  void renameKeepsContent() throws IOException {
    final var content = random(4000);
    this.storage.write(REPO, this.path("up/tmp1"), new ByteArrayInputStream(content));
    this.storage.write(REPO, this.path("up/tmp2"), new ByteArrayInputStream(content));

    assertThat(this.storage.renameObject(this.path("up/tmp1"), "sha256-x").getDiskUsage()).isZero();
    assertThat(this.storage.renameObject(this.path("up/tmp2"), "sha256-x").getDiskUsage())
        .isEqualTo(-4000);
    assertThat(this.read("up/sha256-x")).isEqualTo(content);
  }

  @Test
  @DisplayName("Directories go to the wrapped strategy, a delete to the trash of the repository")
  void deletesGoThrough() throws Exception {
    this.storage.write(REPO, this.path("gone"), new ByteArrayInputStream(random(10)));
    this.storage.createDirectory(this.repoId + "/made");

    this.storage.delete(this.path("gone"));

    assertThat(this.storage.get(this.path("gone"), REPO)).isEmpty();
    assertThat(this.stored("made")).isDirectory();
    assertThat(this.storage.clearTrash().get().filesDeleted()).isZero();
    assertThat(this.storage.listTrash(this.path(""))).hasSize(1);
    assertThat(this.storage.delegate()).isSameAs(this.files);
  }

  @Test
  @DisplayName("A direct path is encrypted with the key of the repository it names")
  void directPathUsesTheRepositoryItNames() throws IOException {
    final var sbom = StoragePath.ofPath("sbom/" + this.repoId + "/x.cdx.json.gz");
    final var content = random(300);

    this.storage.write(this.repoId.toString(), sbom, new ByteArrayInputStream(content));

    final Resource resource = this.storage.get(sbom, this.repoId.toString()).orElseThrow();
    try (var in = resource.getInputStream()) {
      assertThat(in.readAllBytes()).isEqualTo(content);
    }
    assertThat(this.storage.calculatePathUsage(sbom)).isEqualTo(300);
    assertThat(
            ObjectHeader.parse(
                    Files.readAllBytes(this.base.resolve(this.storage.storedPath(sbom).getPath())))
                .keyId())
        .isEqualTo(this.keys.getCurrentKey(this.repoId).keyId());
    assertThat(resource.isFile()).isFalse();
    assertThatThrownBy(resource::getFile).isInstanceOf(IOException.class);
    assertThat(resource.getFilename()).isEqualTo("x.cdx.json.gz");
    assertThat(resource.getDescription()).startsWith("Encrypted ");
    assertThat(resource.exists()).isTrue();
    assertThat(resource.isReadable()).isTrue();
    assertThat(resource.lastModified()).isPositive();
    assertThat(resource).isEqualTo(this.storage.get(sbom, REPO).orElseThrow());
    assertThat(resource.hashCode())
        .isEqualTo(this.storage.get(sbom, REPO).orElseThrow().hashCode());
  }

  @Test
  @DisplayName("A path that names no repository cannot be written, and the source is closed")
  void pathWithoutRepositoryIsRefused() {
    final var closed = new boolean[1];
    final var source =
        new ByteArrayInputStream(new byte[1]) {
          @Override
          public void close() {
            closed[0] = true;
          }
        };

    final var loose = StoragePath.ofPath("loose/file");
    assertThatThrownBy(() -> this.storage.write(REPO, loose, source))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("names no repository");
    assertThat(closed[0]).isTrue();
  }

  @Test
  @DisplayName("An append to an object that cannot be decrypted fails and stores nothing")
  void appendToUnreadableObjectFails() throws IOException {
    Files.createDirectories(this.stored("p").getParent());
    Files.writeString(this.stored("p"), "plain content of a file written before encryption");

    final var path = this.path("p");
    final var data = new byte[] {1};
    assertThatThrownBy(() -> this.storage.append(REPO, path, data))
        .isInstanceOf(UncheckedIOException.class);
    assertThat(Files.readString(this.stored("p"))).startsWith("plain content");
  }

  private static int indexOf(final byte[] haystack, final byte[] needle) {
    outer:
    for (int i = 0; i <= haystack.length - needle.length; i++) {
      for (int j = 0; j < needle.length; j++) {
        if (haystack[i + j] != needle[j]) {
          continue outer;
        }
      }
      return i;
    }
    return -1;
  }
}
