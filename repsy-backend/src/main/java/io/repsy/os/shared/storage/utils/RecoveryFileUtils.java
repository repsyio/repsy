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
package io.repsy.os.shared.storage.utils;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.Base64;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.jspecify.annotations.Nullable;

/**
 * The recovery file of the storage master key (RPS-2951): the master key, its id and a checksum, as
 * text. It is also the format of the key file the panel writes at the first setup, so the recovery
 * file of an installation, copied to the key file of a new one ({@code STORAGE_ENCRYPT_KEY_FILE}),
 * is all that new installation needs to read the old data. A file that holds only the base64 of a
 * key, the {@code STORAGE_ENCRYPT_KEY} value, is read as well.
 *
 * <pre>
 *   # Repsy storage encryption recovery file
 *   key-id: mk-0123456789abcdef
 *   master-key: &lt;base64&gt;
 *   checksum: 0123-4567-89ab
 *   created-at: 2026-12-23T10:00:00Z
 * </pre>
 */
public final class RecoveryFileUtils {

  /** The length of a master key generated in the panel: AES-256. */
  public static final int GENERATED_KEY_LENGTH = 32;

  /** The shortest master key accepted, as {@code SecretCipherService} accepts it. */
  public static final int MIN_KEY_LENGTH = 16;

  private static final String KEY_ID_PREFIX = "mk-";
  private static final byte[] KEY_ID_INFO =
      "repsy/storage/master-key-id".getBytes(StandardCharsets.UTF_8);
  private static final String CHECKSUM_LABEL = "repsy-storage-recovery-v1|";
  private static final String KEY_ID = "key-id:";
  private static final String MASTER_KEY = "master-key:";
  private static final String CHECKSUM = "checksum:";
  private static final int KEY_ID_BYTES = 8;
  private static final int CHECKSUM_BYTES = 6;
  private static final int CHECKSUM_GROUP = 4;

  private RecoveryFileUtils() {}

  /**
   * The id of a master key: {@code mk-} and 16 hex digits of an HMAC-SHA-256 of a fixed label under
   * the key. It names the key without telling anything about it.
   */
  public static String keyIdOf(final byte[] masterKey) {
    try {
      final var mac = Mac.getInstance("HmacSHA256");
      mac.init(new SecretKeySpec(masterKey, "HmacSHA256"));
      final var digest = mac.doFinal(KEY_ID_INFO);

      return KEY_ID_PREFIX + HexFormat.of().formatHex(digest, 0, KEY_ID_BYTES);
    } catch (final GeneralSecurityException e) {
      throw new IllegalStateException("HMAC-SHA-256 is not available", e);
    }
  }

  /**
   * The checksum of the recovery file, {@code xxxx-xxxx-xxxx}: 12 hex digits of a SHA-256 of the
   * key id and the key. The panel asks for it to confirm that the file was saved, and a parse
   * refuses a file whose key does not match it (a typo when the key was copied by hand).
   */
  public static String checksumOf(final byte[] masterKey) {
    try {
      final var digest = MessageDigest.getInstance("SHA-256");
      digest.update((CHECKSUM_LABEL + keyIdOf(masterKey) + "|").getBytes(StandardCharsets.UTF_8));
      final var hex =
          HexFormat.of()
              .formatHex(digest.digest(Base64.getEncoder().encode(masterKey)), 0, CHECKSUM_BYTES);

      return hex.substring(0, CHECKSUM_GROUP)
          + "-"
          + hex.substring(CHECKSUM_GROUP, 2 * CHECKSUM_GROUP)
          + "-"
          + hex.substring(2 * CHECKSUM_GROUP);
    } catch (final GeneralSecurityException e) {
      throw new IllegalStateException("SHA-256 is not available", e);
    }
  }

  /** A checksum as the user may type it: case, spaces and dashes do not matter. */
  public static String normalizeChecksum(final String checksum) {
    return checksum.replaceAll("[\\s-]", "").toLowerCase(Locale.ROOT);
  }

  /** The text of the recovery file of {@code masterKey}. */
  public static String format(final byte[] masterKey, final Instant createdAt) {
    return """
        # Repsy storage encryption recovery file.
        # It holds the master key that wraps the key of every repository. Without it the stored
        # artifacts cannot be read after the loss of this installation: keep it offline, apart from
        # the database and the storage backups. To restore, set STORAGE_ENCRYPT_KEY to the
        # master-key value, or copy this file to STORAGE_ENCRYPT_KEY_FILE, before the first start.
        %s %s
        %s %s
        %s %s
        created-at: %s
        """
        .formatted(
            KEY_ID,
            keyIdOf(masterKey),
            MASTER_KEY,
            Base64.getEncoder().encodeToString(masterKey),
            CHECKSUM,
            checksumOf(masterKey),
            createdAt);
  }

  /**
   * The master key of a recovery file, or of a file that holds only its base64.
   *
   * @throws IllegalArgumentException when the file holds no key, the key is not base64 or too
   *     short, or the key id or checksum the file states does not match the key
   */
  public static byte[] parse(final String content) {
    final var fields = readFields(content);
    final var key = fields.get(MASTER_KEY);

    if (key == null) {
      throw new IllegalArgumentException("The file holds no master-key line");
    }

    final var bytes = decodeKey(key);
    checkStated("key id", fields.get(KEY_ID), keyIdOf(bytes));
    checkChecksum(fields.get(CHECKSUM), bytes);

    return bytes;
  }

  /** The labelled lines of a recovery file by label; a bare line is the key. */
  private static Map<String, String> readFields(final String content) {
    final var fields = new HashMap<String, String>();

    for (final var raw : content.lines().toList()) {
      final var line = raw.strip();

      if (!isCommentOrBlank(line)) {
        readField(line, fields);
      }
    }

    return fields;
  }

  private static void readField(final String line, final Map<String, String> fields) {
    for (final var label : List.of(MASTER_KEY, KEY_ID, CHECKSUM)) {
      if (line.startsWith(label)) {
        fields.put(label, valueOf(line, label));
        return;
      }
    }

    if (!line.contains(":")) {
      fields.putIfAbsent(MASTER_KEY, line);
    }
  }

  private static boolean isCommentOrBlank(final String line) {
    return line.isEmpty() || line.startsWith("#");
  }

  private static void checkChecksum(final @Nullable String stated, final byte[] key) {
    if (stated != null && !normalizeChecksum(stated).equals(normalizeChecksum(checksumOf(key)))) {
      throw new IllegalArgumentException(
          "The checksum of the file does not match its master key: the key was changed");
    }
  }

  /**
   * A master key from its base64.
   *
   * @throws IllegalArgumentException when it is not base64 or shorter than {@value #MIN_KEY_LENGTH}
   *     bytes
   */
  public static byte[] decodeKey(final String base64) {
    final byte[] bytes;

    try {
      bytes = Base64.getDecoder().decode(base64.strip());
    } catch (final IllegalArgumentException _) {
      throw new IllegalArgumentException("The master key is not valid base64");
    }

    if (bytes.length < MIN_KEY_LENGTH) {
      throw new IllegalArgumentException(
          "The master key must decode to at least %d bytes".formatted(MIN_KEY_LENGTH));
    }

    return bytes;
  }

  private static void checkStated(
      final String what, final @Nullable String stated, final String actual) {
    if (stated != null && !stated.equals(actual)) {
      throw new IllegalArgumentException(
          "The %s of the file (%s) does not match its master key (%s)"
              .formatted(what, stated, actual));
    }
  }

  private static String valueOf(final String line, final String label) {
    return line.substring(label.length()).strip();
  }
}
