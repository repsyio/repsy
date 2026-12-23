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
import io.repsy.libs.storage.core.exceptions.InvalidStoragePathException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.Base64;
import java.util.Optional;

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
 * (n + 16) / 3)} characters. A stored name longer than {@value #MAX_SEGMENT_LENGTH} characters (the
 * file name limit of the common file systems) is refused with an {@link
 * InvalidStoragePathException}: names of up to {@value #MAX_NAME_LENGTH} bytes fit.
 */
public final class PathSegmentCipher {

  /** The longest stored name: the file name limit of ext4, XFS, APFS and NTFS. */
  public static final int MAX_SEGMENT_LENGTH = 255;

  /** The longest plaintext name, in UTF-8 bytes, whose stored name fits. */
  public static final int MAX_NAME_LENGTH = 175;

  /** The HKDF {@code info} of the path key. Part of the stored format: never change it. */
  static final String PATH_KEY_INFO = "repsy-storage-path-v1";

  /** The synthetic IV that AES-SIV puts in front of the ciphertext. */
  private static final int SIV_LENGTH = 16;

  /** AES-256-SIV takes two AES-256 keys. */
  private static final int SIV_KEY_LENGTH = 64;

  /** Base64 writes 4 characters for every 3 bytes. */
  private static final int ENCODED_GROUP = 4;

  private static final int DECODED_GROUP = 3;

  private static final Base64.Encoder ENCODER = Base64.getUrlEncoder().withoutPadding();
  private static final Base64.Decoder DECODER = Base64.getUrlDecoder();

  private final DeterministicAead siv;

  /** The cipher of the path key derived from {@code repoKey}. */
  public PathSegmentCipher(final byte[] repoKey) {
    try {
      this.siv =
          new AesSiv(
              Hkdf.computeHkdf(
                  "HMACSHA256",
                  repoKey,
                  new byte[0],
                  PATH_KEY_INFO.getBytes(StandardCharsets.UTF_8),
                  SIV_KEY_LENGTH));
    } catch (final GeneralSecurityException e) {
      throw new IllegalStateException("AES-SIV is not available", e);
    }
  }

  /**
   * The stored name of {@code name} in the directory {@code parent}.
   *
   * @throws InvalidStoragePathException when the stored name would be longer than {@value
   *     #MAX_SEGMENT_LENGTH} characters
   */
  public String encrypt(final String name, final String parent) {
    final byte[] plaintext = name.getBytes(StandardCharsets.UTF_8);

    if (plaintext.length > MAX_NAME_LENGTH) {
      throw new InvalidStoragePathException(
          "A path segment of %d bytes is above the %d bytes an encrypted name can hold"
              .formatted(plaintext.length, MAX_NAME_LENGTH));
    }

    try {
      return ENCODER.encodeToString(
          this.siv.encryptDeterministically(plaintext, associatedData(parent)));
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
      final byte[] ciphertext = DECODER.decode(stored);

      return Optional.of(
          new String(
              this.siv.decryptDeterministically(ciphertext, associatedData(parent)),
              StandardCharsets.UTF_8));
    } catch (final IllegalArgumentException | GeneralSecurityException _) {
      return Optional.empty();
    }
  }

  /** The length of the stored name of a name of {@code nameBytes} UTF-8 bytes. */
  public static long encodedLength(final long nameBytes) {
    return Math.ceilDiv(ENCODED_GROUP * (nameBytes + SIV_LENGTH), DECODED_GROUP);
  }

  private static byte[] associatedData(final String parent) {
    return parent.getBytes(StandardCharsets.UTF_8);
  }
}
