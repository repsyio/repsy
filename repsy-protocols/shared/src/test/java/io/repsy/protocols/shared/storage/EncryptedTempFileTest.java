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
package io.repsy.protocols.shared.storage;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Arrays;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

@DisplayName("EncryptedTempFile (RPS-2953)")
class EncryptedTempFileTest {

  private static final byte[] CONTENT =
      "plaintext marker of the upload ".repeat(5_000).getBytes(StandardCharsets.UTF_8);

  @TempDir private Path dir;

  private EncryptedTempFile written() throws Exception {
    final var file = EncryptedTempFile.create(this.dir, "enc-test-");

    try (final var out = file.openOutputStream()) {
      out.write(CONTENT);
    }
    return file;
  }

  /** Whether {@code haystack} holds {@code needle} anywhere. */
  static boolean contains(final byte[] haystack, final byte[] needle) {
    for (int i = 0; i + needle.length <= haystack.length; i++) {
      if (Arrays.equals(haystack, i, i + needle.length, needle, 0, needle.length)) {
        return true;
      }
    }
    return false;
  }

  @Test
  @DisplayName("the bytes on disk are not the plaintext, and read back as the plaintext")
  void encryptsOnDiskAndReadsBack() throws Exception {
    try (final var file = this.written()) {
      final var onDisk = Files.readAllBytes(file.path());

      assertThat(onDisk).hasSize(CONTENT.length);
      assertThat(contains(onDisk, "plaintext marker".getBytes(StandardCharsets.UTF_8))).isFalse();
      assertThat(file.size()).isEqualTo(CONTENT.length);

      try (final var in = file.openInputStream()) {
        assertThat(in.readAllBytes()).isEqualTo(CONTENT);
      }
    }
  }

  @ParameterizedTest(name = "offset {0}")
  @ValueSource(longs = {0, 1, 15, 16, 17, 4095, 100_000})
  @DisplayName("openInputStream(offset) reads the plaintext from that offset")
  void readsFromAnyOffset(final long offset) throws Exception {
    try (final var file = this.written();
        final var in = file.openInputStream(offset)) {
      assertThat(in.readAllBytes())
          .isEqualTo(Arrays.copyOfRange(CONTENT, (int) offset, CONTENT.length));
    }
  }

  @Test
  @DisplayName("two files of the same plaintext have different bytes on disk")
  void everyFileHasItsOwnKey() throws Exception {
    try (final var first = this.written();
        final var second = this.written()) {
      assertThat(Files.readAllBytes(first.path())).isNotEqualTo(Files.readAllBytes(second.path()));
    }
  }

  @Test
  @DisplayName("every write uses a new initial counter, and the file reads back as written last")
  void rewriteUsesANewCounter() throws Exception {
    try (final var file = this.written()) {
      final var first = Files.readAllBytes(file.path());

      try (final var out = file.openOutputStream()) {
        out.write(CONTENT);
      }

      assertThat(Files.readAllBytes(file.path())).isNotEqualTo(first);
      try (final var in = file.openInputStream(17)) {
        assertThat(in.readAllBytes()).isEqualTo(Arrays.copyOfRange(CONTENT, 17, CONTENT.length));
      }
    }
  }

  @Test
  @DisplayName("close() deletes the file, and a second close() does nothing")
  void closeDeletes() throws Exception {
    final var file = this.written();
    file.close();
    file.close();

    assertThat(file.path()).doesNotExist();
  }

  @Test
  @DisplayName("the file is readable by its owner only")
  void ownerOnly() throws Exception {
    try (final var file = this.written()) {
      if (FileSystems.getDefault().supportedFileAttributeViews().contains("posix")) {
        assertThat(PosixFilePermissions.toString(Files.getPosixFilePermissions(file.path())))
            .isEqualTo("rw-------");
      }
    }
  }

  @Test
  @DisplayName("create(null, ...) uses the default temporary directory")
  void defaultDirectory() throws Exception {
    try (final var file = EncryptedTempFile.create(null, "enc-test-")) {
      assertThat(file.path())
          .hasParentRaw(Path.of(System.getProperty("java.io.tmpdir")).toAbsolutePath());
    }
  }
}
