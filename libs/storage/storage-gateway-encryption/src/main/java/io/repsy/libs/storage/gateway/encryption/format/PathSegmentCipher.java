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
package io.repsy.libs.storage.gateway.encryption.format;

import com.google.crypto.tink.DeterministicAead;
import com.google.crypto.tink.subtle.AesSiv;
import com.google.crypto.tink.subtle.Hkdf;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.Base64;
import java.util.Optional;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * Encrypts the name of one path segment (RPS-2967): AES-256-SIV (Tink's {@link DeterministicAead}),
 * encoded as unpadded base64url. The same name under the same parent always gives the same stored
 * name, so a directory can be listed and an object found by its name; the stored name is valid as
 * an S3 key segment and as a file name.
 *
 * <p>The key is derived from the repository data key with HKDF-SHA256 and its own {@code info}
 * ({@value #PATH_KEY_INFO}), so it is never the content key. The associated data is the plaintext
 * path of the parent directory, below the repository: the same name in two directories ({@code
 * 1.0.0}, {@code maven-metadata.xml}) gets two different stored names, so a listing does not show
 * which directories hold the same names.
 *
 * <p>The stored name of an {@code n}-byte name is {@link #encodedLength}{@code (n)} = {@code ceil(4
 * (n + 16) / 3)} characters. A name too long for that (the path mapper decides) is stored under its
 * {@linkplain #hashedName hashed name} instead: {@value #HASHED_NAME_PREFIX} and the base64url
 * HMAC-SHA256 of the parent and the name, {@value #HASHED_NAME_LENGTH} characters whatever the
 * name. Its ciphertext ({@link #encryptToBytes}) is kept in a name record next to it, the object of
 * the same name with {@value #NAME_RECORD_SUFFIX} appended, from which a listing reads the name
 * back. Neither {@code ~} nor {@code .} is a base64url character, so the three kinds of stored
 * names never collide.
 */
public final class PathSegmentCipher {

  /** The longest stored name: the file name limit of ext4, XFS, APFS and NTFS. */
  public static final int MAX_SEGMENT_LENGTH = 255;

  /** The first character of a hashed name. */
  public static final String HASHED_NAME_PREFIX = "~";

  /** What the name record of a hashed name appends to it. */
  public static final String NAME_RECORD_SUFFIX = ".name";

  /** The length of a hashed name: the prefix and 32 bytes of HMAC in base64url. */
  public static final int HASHED_NAME_LENGTH = 44;

  /** The HKDF {@code info} of the path key. Part of the stored format: never change it. */
  static final String PATH_KEY_INFO = "repsy-storage-path-v1";

  /** The HKDF {@code info} of the key of the hashed names. Part of the stored format. */
  static final String HASH_KEY_INFO = "repsy-storage-path-hash-v1";

  private static final String HMAC = "HmacSHA256";

  /** The synthetic IV that AES-SIV puts in front of the ciphertext. */
  private static final int SIV_LENGTH = 16;

  /** AES-256-SIV takes two AES-256 keys. */
  private static final int SIV_KEY_LENGTH = 64;

  private static final int HASH_KEY_LENGTH = 32;

  /** Base64 writes 4 characters for every 3 bytes. */
  private static final int ENCODED_GROUP = 4;

  private static final int DECODED_GROUP = 3;

  private static final Base64.Encoder ENCODER = Base64.getUrlEncoder().withoutPadding();
  private static final Base64.Decoder DECODER = Base64.getUrlDecoder();

  private final DeterministicAead siv;
  private final SecretKeySpec hashKey;

  /** The cipher of the path key derived from {@code repoKey}. */
  public PathSegmentCipher(final byte[] repoKey) {
    try {
      this.siv = new AesSiv(derive(repoKey, PATH_KEY_INFO, SIV_KEY_LENGTH));
      this.hashKey = new SecretKeySpec(derive(repoKey, HASH_KEY_INFO, HASH_KEY_LENGTH), HMAC);
    } catch (final GeneralSecurityException e) {
      throw new IllegalStateException("AES-SIV is not available", e);
    }
  }

  private static byte[] derive(final byte[] repoKey, final String info, final int length)
      throws GeneralSecurityException {
    return Hkdf.computeHkdf(
        "HMACSHA256", repoKey, new byte[0], info.getBytes(StandardCharsets.UTF_8), length);
  }

  /** The stored name of {@code name} in the directory {@code parent}, of any length. */
  public String encrypt(final String name, final String parent) {
    return ENCODER.encodeToString(this.encryptToBytes(name, parent));
  }

  /** The ciphertext of {@code name} in the directory {@code parent}: what a name record holds. */
  public byte[] encryptToBytes(final String name, final String parent) {
    try {
      return this.siv.encryptDeterministically(
          name.getBytes(StandardCharsets.UTF_8), associatedData(parent));
    } catch (final GeneralSecurityException e) {
      throw new IllegalStateException("The path segment cannot be encrypted", e);
    }
  }

  /**
   * The name that {@code stored} is the stored name of in the directory {@code parent}, or empty
   * when it is not one: a name stored without the path encryption, under another key or another
   * parent, or not base64url at all.
   */
  public Optional<String> decrypt(final String stored, final String parent) {
    try {
      return this.decrypt(DECODER.decode(stored), parent);
    } catch (final IllegalArgumentException _) {
      return Optional.empty();
    }
  }

  /** The name of the ciphertext {@code ciphertext} in {@code parent}, or empty if it is not one. */
  public Optional<String> decrypt(final byte[] ciphertext, final String parent) {
    try {
      return Optional.of(
          new String(
              this.siv.decryptDeterministically(ciphertext, associatedData(parent)),
              StandardCharsets.UTF_8));
    } catch (final GeneralSecurityException _) {
      return Optional.empty();
    }
  }

  /**
   * The hashed name of {@code name} in the directory {@code parent}: {@value #HASHED_NAME_PREFIX}
   * and the HMAC-SHA256 of the length of the parent, the parent and the name.
   */
  public String hashedName(final String name, final String parent) {
    final byte[] parentBytes = associatedData(parent);

    try {
      final Mac mac = Mac.getInstance(HMAC);
      mac.init(this.hashKey);
      mac.update(ByteBuffer.allocate(Integer.BYTES).putInt(parentBytes.length).array());
      mac.update(parentBytes);
      mac.update(name.getBytes(StandardCharsets.UTF_8));

      return HASHED_NAME_PREFIX + ENCODER.encodeToString(mac.doFinal());
    } catch (final GeneralSecurityException e) {
      throw new IllegalStateException("HMAC-SHA256 is not available", e);
    }
  }

  /** Whether {@code stored} is a hashed name. */
  public static boolean isHashedName(final String stored) {
    return stored.startsWith(HASHED_NAME_PREFIX) && !stored.endsWith(NAME_RECORD_SUFFIX);
  }

  /** Whether {@code stored} is the name record of a hashed name. */
  public static boolean isNameRecord(final String stored) {
    return stored.startsWith(HASHED_NAME_PREFIX) && stored.endsWith(NAME_RECORD_SUFFIX);
  }

  /** The length of the stored name of a name of {@code nameBytes} UTF-8 bytes. */
  public static long encodedLength(final long nameBytes) {
    return Math.ceilDiv(ENCODED_GROUP * (nameBytes + SIV_LENGTH), DECODED_GROUP);
  }

  private static byte[] associatedData(final String parent) {
    return parent.getBytes(StandardCharsets.UTF_8);
  }
}
