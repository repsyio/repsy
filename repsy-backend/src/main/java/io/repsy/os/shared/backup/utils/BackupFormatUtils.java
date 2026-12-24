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

import com.google.crypto.tink.StreamingAead;
import io.repsy.libs.storage.gateway.encryption.format.EncryptionAlgorithm;
import io.repsy.os.shared.backup.dtos.BackupHeader;
import io.repsy.os.shared.backup.dtos.StoredBackup;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.Arrays;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * The format of an encrypted database backup (RPS-2971).
 *
 * <p>An object is a plaintext header ({@code RPSYDBK1}, a version byte, the id of the master key
 * and the database dialect) followed by the dump, encrypted with Tink's {@code AES256_GCM_HKDF_1MB}
 * streaming AEAD, the algorithm of the artifacts, with the header as its associated data. The key
 * is derived from the master key with HKDF-SHA-256 for the purpose {@value #KEY_PURPOSE}; the
 * streaming AEAD derives a content key per object from it and a random salt, so no two backups
 * share a content key.
 *
 * <p>The object name, {@code repsy-db-<time>-<key id>.<dialect>.rbk}, repeats the time, the key id
 * and the dialect, so a restore picks its backup from a listing without reading any object.
 */
public final class BackupFormatUtils {

  /** The HKDF purpose of the backup key: a new version gets a new purpose. */
  public static final String KEY_PURPOSE = "repsy/database-backup/v1";

  private static final byte[] MAGIC = "RPSYDBK1".getBytes(StandardCharsets.US_ASCII);
  private static final int VERSION = 1;
  private static final int MAX_FIELD_LENGTH = 64;
  private static final String PREFIX = "repsy-db-";
  private static final String SUFFIX = ".rbk";
  private static final DateTimeFormatter TIME =
      DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmssSSS'Z'").withZone(ZoneOffset.UTC);
  private static final Pattern NAME =
      Pattern.compile(
          Pattern.quote(PREFIX)
              + "(?<time>\\d{8}T\\d{9}Z)-(?<key>mk-[0-9a-f]+)\\.(?<dialect>[a-z0-9]+)"
              + Pattern.quote(SUFFIX));

  private BackupFormatUtils() {}

  /** The object name of a backup taken at {@code createdAt}. */
  public static String objectName(
      final Instant createdAt, final String keyId, final String dialect) {
    return PREFIX + TIME.format(createdAt) + "-" + keyId + "." + dialect + SUFFIX;
  }

  /** The backup an object name describes, or empty for an object that is no backup. */
  public static Optional<StoredBackup> parseName(final String name, final long size) {
    final var matcher = NAME.matcher(name);

    if (!matcher.matches()) {
      return Optional.empty();
    }

    try {
      final var createdAt = Instant.from(TIME.parse(matcher.group("time")));
      return Optional.of(
          new StoredBackup(name, createdAt, matcher.group("key"), matcher.group("dialect"), size));
    } catch (final DateTimeParseException _) {
      return Optional.empty();
    }
  }

  /** Encrypts the dump {@code plain} into {@code target}. */
  public static void encrypt(
      final Path plain,
      final Path target,
      final byte[] backupKey,
      final String keyId,
      final String dialect)
      throws IOException {
    final var header = header(keyId, dialect);

    try (var out = Files.newOutputStream(target);
        var in = Files.newInputStream(plain)) {
      out.write(header);

      try (var encrypting = aead(backupKey).newEncryptingStream(out, header)) {
        in.transferTo(encrypting);
      } catch (final GeneralSecurityException e) {
        throw new IOException("The backup cannot be encrypted", e);
      }
    }
  }

  /**
   * Reads the header of an encrypted backup.
   *
   * @throws IOException when {@code in} is no backup of this format
   */
  public static BackupHeader readHeader(final InputStream in) throws IOException {
    final var magic = in.readNBytes(MAGIC.length);
    final int version = in.read();

    if (!Arrays.equals(magic, MAGIC) || version != VERSION) {
      throw new IOException("The object is not a Repsy database backup of a known version");
    }

    final var keyId = readField(in);
    final var dialect = readField(in);

    return new BackupHeader(keyId, dialect);
  }

  /**
   * Decrypts the rest of {@code in}, after its header, into {@code target}.
   *
   * @throws IOException when the key is wrong or the object was changed
   */
  public static void decrypt(
      final InputStream in, final BackupHeader header, final byte[] backupKey, final Path target)
      throws IOException {
    final var associatedData = header(header.keyId(), header.dialect());

    try (var decrypting = aead(backupKey).newDecryptingStream(in, associatedData);
        var out = Files.newOutputStream(target)) {
      decrypting.transferTo(out);
    } catch (final GeneralSecurityException e) {
      throw new IOException("The backup cannot be decrypted", e);
    }
  }

  private static StreamingAead aead(final byte[] backupKey) {
    return EncryptionAlgorithm.AES256_GCM_HKDF_1MB.streamingAead(backupKey);
  }

  /** The header: the magic, the version, then each field as its UTF-8 length byte and bytes. */
  private static byte[] header(final String keyId, final String dialect) {
    final var bytes = new ByteArrayOutputStream();
    bytes.writeBytes(MAGIC);
    bytes.write(VERSION);
    writeField(bytes, keyId);
    writeField(bytes, dialect);
    return bytes.toByteArray();
  }

  private static void writeField(final ByteArrayOutputStream bytes, final String value) {
    final var encoded = value.getBytes(StandardCharsets.UTF_8);

    if (encoded.length == 0 || encoded.length > MAX_FIELD_LENGTH) {
      throw new IllegalArgumentException("A backup header field must have 1 to 64 bytes");
    }

    bytes.write(encoded.length);
    bytes.writeBytes(encoded);
  }

  private static String readField(final InputStream in) throws IOException {
    final int length = in.read();

    if (length < 1 || length > MAX_FIELD_LENGTH) {
      throw new IOException("The header of the backup is damaged");
    }

    final var encoded = in.readNBytes(length);

    if (encoded.length != length) {
      throw new IOException("The header of the backup is damaged");
    }

    return new String(encoded, StandardCharsets.UTF_8);
  }
}
