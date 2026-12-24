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
package io.repsy.os.shared.backup.utils;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Arrays;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

@DisplayName("Database backup format (RPS-2971)")
class BackupFormatUtilsTest {

  private static final String KEY_ID = "mk-0123456789abcdef";
  private static final String DUMP =
      "CREATE TABLE repo (name varchar); INSERT INTO repo VALUES ('x');";

  @TempDir private Path dir;

  private static byte[] key(final int value) {
    final var bytes = new byte[32];
    Arrays.fill(bytes, (byte) value);
    return bytes;
  }

  private Path encrypted(final byte[] key) throws IOException {
    final var plain = Files.writeString(this.dir.resolve("dump"), DUMP);
    final var target = this.dir.resolve("backup");
    BackupFormatUtils.encrypt(plain, target, key, KEY_ID, "postgresql");
    return target;
  }

  @Test
  @DisplayName("names a backup by its time, key id and dialect, and reads the name back")
  void namesRoundTrip() {
    final var createdAt = Instant.parse("2026-12-23T02:30:00.123Z");
    final var name = BackupFormatUtils.objectName(createdAt, KEY_ID, "h2");

    assertThat(name).isEqualTo("repsy-db-20261223T023000123Z-mk-0123456789abcdef.h2.rbk");
    assertThat(BackupFormatUtils.parseName(name, 42))
        .hasValueSatisfying(
            backup -> {
              assertThat(backup.createdAt()).isEqualTo(createdAt);
              assertThat(backup.keyId()).isEqualTo(KEY_ID);
              assertThat(backup.dialect()).isEqualTo("h2");
              assertThat(backup.size()).isEqualTo(42);
            });
  }

  @Test
  @DisplayName("ignores an object that is no backup")
  void ignoresOtherNames() {
    assertThat(BackupFormatUtils.parseName("notes.txt", 1)).isEmpty();
    assertThat(BackupFormatUtils.parseName("repsy-db-20261399T999999999Z-mk-01.h2.rbk", 1))
        .isEmpty();
  }

  @Test
  @DisplayName("encrypts the dump behind a plaintext header and decrypts it with the same key")
  void encryptsAndDecrypts() throws IOException {
    final var target = this.encrypted(key(7));
    final var stored = Files.readAllBytes(target);

    assertThat(new String(stored, StandardCharsets.ISO_8859_1))
        .startsWith("RPSYDBK1")
        .contains(KEY_ID)
        .doesNotContain("CREATE TABLE")
        .doesNotContain("repo");

    final var restored = this.dir.resolve("restored");
    try (var in = Files.newInputStream(target)) {
      final var header = BackupFormatUtils.readHeader(in);
      assertThat(header.keyId()).isEqualTo(KEY_ID);
      assertThat(header.dialect()).isEqualTo("postgresql");
      BackupFormatUtils.decrypt(in, header, key(7), restored);
    }

    assertThat(Files.readString(restored)).isEqualTo(DUMP);
  }

  @Test
  @DisplayName("another key does not decrypt")
  void otherKeyFails() throws IOException {
    final var target = this.encrypted(key(7));

    try (var in = Files.newInputStream(target)) {
      final var header = BackupFormatUtils.readHeader(in);
      final var restored = this.dir.resolve("restored");
      assertThatThrownBy(() -> BackupFormatUtils.decrypt(in, header, key(8), restored))
          .isInstanceOf(IOException.class);
    }
  }

  @Test
  @DisplayName("a changed header fails the decryption, it is the associated data")
  void changedHeaderFails() throws IOException {
    final var stored = Files.readAllBytes(this.encrypted(key(7)));
    final int dialectStart = new String(stored, StandardCharsets.ISO_8859_1).indexOf("postgresql");
    stored[dialectStart] = (byte) 'q';

    try (var in = new ByteArrayInputStream(stored)) {
      final var header = BackupFormatUtils.readHeader(in);
      final var restored = this.dir.resolve("restored");
      assertThatThrownBy(() -> BackupFormatUtils.decrypt(in, header, key(7), restored))
          .isInstanceOf(IOException.class);
    }
  }

  @Test
  @DisplayName("refuses what is no backup, or a damaged header")
  void refusesOtherContent() {
    final var zip =
        new ByteArrayInputStream("PK\u0003\u0004 a zip".getBytes(StandardCharsets.UTF_8));
    assertThatThrownBy(() -> BackupFormatUtils.readHeader(zip))
        .isInstanceOf(IOException.class)
        .hasMessageContaining("not a Repsy database backup");

    final var truncated =
        new ByteArrayInputStream("RPSYDBK1\u0001\u0010mk".getBytes(StandardCharsets.ISO_8859_1));
    assertThatThrownBy(() -> BackupFormatUtils.readHeader(truncated))
        .isInstanceOf(IOException.class)
        .hasMessageContaining("damaged");

    final var empty =
        new ByteArrayInputStream("RPSYDBK1\u0001\u0000".getBytes(StandardCharsets.ISO_8859_1));
    assertThatThrownBy(() -> BackupFormatUtils.readHeader(empty)).isInstanceOf(IOException.class);
  }

  @Test
  @DisplayName("refuses a header field it could not read back")
  void refusesOversizedFields() {
    final var plain = this.dir.resolve("dump");
    final var target = this.dir.resolve("backup");
    final var backupKey = key(7);

    assertThatThrownBy(() -> BackupFormatUtils.encrypt(plain, target, backupKey, "", "postgresql"))
        .isInstanceOf(IllegalArgumentException.class);
  }
}
