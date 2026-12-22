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

import com.google.crypto.tink.StreamingAead;
import com.google.crypto.tink.subtle.AesGcmHkdfStreaming;
import io.repsy.libs.storage.gateway.encryption.exceptions.EncryptedObjectException;
import java.security.GeneralSecurityException;
import java.util.Arrays;

/**
 * The content encryption algorithms, by the id an {@link ObjectHeader} stores. The id is part of
 * the stored format: never change or reuse one, add a new constant instead.
 */
public enum EncryptionAlgorithm {

  /**
   * Tink's {@code AES256_GCM_HKDF_1MB} streaming AEAD: a content key derived per object with
   * HKDF-SHA256 from the repository key and a random salt, AES-256-GCM segments of 1 MiB, each
   * authenticated, the last one flagged so a truncation is detected. Segments decrypt on their own,
   * so a range read decrypts only the segments it needs.
   */
  AES256_GCM_HKDF_1MB(1);

  /** The length of a ciphertext segment. */
  static final int SEGMENT_SIZE = 1 << 20;

  /** The header Tink writes: its length byte, a 32-byte salt and a 7-byte nonce prefix. */
  static final int TINK_HEADER_LENGTH = 1 + 32 + 7;

  /** The GCM tag of every segment. */
  static final int TAG_LENGTH = 16;

  private static final int KEY_LENGTH = 32;

  private final int id;

  EncryptionAlgorithm(final int id) {
    this.id = id;
  }

  public int id() {
    return this.id;
  }

  /**
   * The algorithm of {@code id}.
   *
   * @throws EncryptedObjectException when no algorithm has it
   */
  public static EncryptionAlgorithm of(final int id) throws EncryptedObjectException {
    return Arrays.stream(values())
        .filter(algorithm -> algorithm.id == id)
        .findFirst()
        .orElseThrow(() -> new EncryptedObjectException("Unknown encryption algorithm " + id));
  }

  /** The streaming AEAD of this algorithm keyed with {@code repoKey}. */
  public StreamingAead streamingAead(final byte[] repoKey) {
    try {
      return new AesGcmHkdfStreaming(repoKey, "HmacSha256", KEY_LENGTH, SEGMENT_SIZE, 0);
    } catch (final GeneralSecurityException e) {
      throw new IllegalStateException("AES-GCM-HKDF streaming is not available", e);
    }
  }

  /**
   * The size of the content of an object of {@code objectSize} stored bytes (the {@link
   * ObjectHeader} included). The ciphertext size is a fixed function of the plaintext size, so no
   * size has to be stored: {@code c = tinkHeader + plaintext + tag * segments}, where every segment
   * but the last fills {@link #SEGMENT_SIZE}. An object too short to hold an encrypted empty
   * content answers 0.
   */
  public static long plaintextSize(final long objectSize) {
    final long ciphertext = objectSize - ObjectHeader.LENGTH;

    if (ciphertext < TINK_HEADER_LENGTH + TAG_LENGTH) {
      return 0;
    }

    final long segments = Math.ceilDiv(ciphertext, SEGMENT_SIZE);

    return ciphertext - TINK_HEADER_LENGTH - TAG_LENGTH * segments;
  }

  /** The stored size of an object whose content is {@code plaintextSize} bytes. */
  public static long objectSize(final long plaintextSize) {
    final long firstSegment = (long) SEGMENT_SIZE - TINK_HEADER_LENGTH - TAG_LENGTH;
    final long segments =
        plaintextSize <= firstSegment
            ? 1
            : 1 + Math.ceilDiv(plaintextSize - firstSegment, (long) SEGMENT_SIZE - TAG_LENGTH);

    return ObjectHeader.LENGTH + TINK_HEADER_LENGTH + plaintextSize + TAG_LENGTH * segments;
  }
}
