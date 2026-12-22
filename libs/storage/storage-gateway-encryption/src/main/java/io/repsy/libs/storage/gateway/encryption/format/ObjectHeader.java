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

import io.repsy.libs.storage.gateway.encryption.exceptions.EncryptedObjectException;
import java.nio.ByteBuffer;
import java.util.UUID;

/**
 * The header in front of every encrypted object, {@value #LENGTH} bytes:
 *
 * <pre>
 *   magic "RPSE" (4) | format version (1) | algorithm id (1) | repository key id (16, a UUID)
 * </pre>
 *
 * <p>It is the associated data of the encryption, so changing any of its bytes fails the read. A
 * later algorithm gets a new id: objects written with an older one stay readable, and nothing has
 * to be rewritten to change the algorithm of new objects.
 *
 * @param algorithmId the {@link EncryptionAlgorithm} id of the content
 * @param keyId the id of the repository key the content key is derived from
 */
public record ObjectHeader(int algorithmId, UUID keyId) {

  /** The length of the header in bytes. */
  public static final int LENGTH = 22;

  /** The format version this code writes. */
  public static final int FORMAT_VERSION = 1;

  private static final int MAGIC = 0x52505345; // "RPSE"

  /** The header bytes. */
  public byte[] toBytes() {
    return ByteBuffer.allocate(LENGTH)
        .putInt(MAGIC)
        .put((byte) FORMAT_VERSION)
        .put((byte) this.algorithmId)
        .putLong(this.keyId.getMostSignificantBits())
        .putLong(this.keyId.getLeastSignificantBits())
        .array();
  }

  /**
   * Reads a header.
   *
   * @throws EncryptedObjectException when {@code bytes} is shorter than a header, or its magic or
   *     format version is not this format's
   */
  public static ObjectHeader parse(final byte[] bytes) throws EncryptedObjectException {
    if (bytes.length < LENGTH) {
      throw new EncryptedObjectException("The object is too short to be encrypted");
    }

    final var buffer = ByteBuffer.wrap(bytes, 0, LENGTH);

    if (buffer.getInt() != MAGIC) {
      throw new EncryptedObjectException("The object is not encrypted (no header)");
    }

    final int formatVersion = Byte.toUnsignedInt(buffer.get());

    if (formatVersion != FORMAT_VERSION) {
      throw new EncryptedObjectException(
          "Unknown encrypted object format version " + formatVersion);
    }

    final int algorithmId = Byte.toUnsignedInt(buffer.get());

    return new ObjectHeader(algorithmId, new UUID(buffer.getLong(), buffer.getLong()));
  }
}
