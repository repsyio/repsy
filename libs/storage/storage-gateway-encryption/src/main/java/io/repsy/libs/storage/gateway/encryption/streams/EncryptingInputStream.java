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
package io.repsy.libs.storage.gateway.encryption.streams;

import io.repsy.libs.storage.gateway.encryption.dtos.RepoKey;
import io.repsy.libs.storage.gateway.encryption.format.EncryptionAlgorithm;
import io.repsy.libs.storage.gateway.encryption.format.ObjectHeader;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.security.GeneralSecurityException;
import java.util.Objects;

/**
 * The encrypted form of a plaintext stream, read as it is pulled: the {@link ObjectHeader}, then
 * the streaming AEAD ciphertext. It hands a storage strategy that writes from an {@link
 * InputStream} the bytes to store without holding the content in memory: at most one segment (1
 * MiB) and a read chunk are buffered.
 */
public final class EncryptingInputStream extends InputStream {

  private static final int CHUNK_SIZE = 64 * 1024;

  private final InputStream source;
  private final ExposedBuffer buffer = new ExposedBuffer();
  private final OutputStream encryptor;
  private final byte[] chunk = new byte[CHUNK_SIZE];

  private byte[] pending = new byte[0];
  private int position;
  private int limit;
  private long plaintextBytes;
  private boolean finished;

  public EncryptingInputStream(
      final InputStream source, final RepoKey key, final EncryptionAlgorithm algorithm)
      throws IOException {
    this.source = source;

    final var header = new ObjectHeader(algorithm.id(), key.keyId()).toBytes();
    this.buffer.write(header);

    try {
      this.encryptor = algorithm.streamingAead(key.key()).newEncryptingStream(this.buffer, header);
    } catch (final GeneralSecurityException e) {
      throw new IOException("The content cannot be encrypted", e);
    }

    this.takeBuffer();
  }

  /** How many plaintext bytes were read from the source so far. */
  public long plaintextBytes() {
    return this.plaintextBytes;
  }

  @Override
  public int read() throws IOException {
    final var single = new byte[1];
    final int n = this.read(single, 0, 1);

    return n < 0 ? -1 : Byte.toUnsignedInt(single[0]);
  }

  @Override
  public int read(final byte[] target, final int offset, final int length) throws IOException {
    Objects.checkFromIndexSize(offset, length, target.length);

    if (length == 0) {
      return 0;
    }

    while (this.position == this.limit) {
      if (this.finished) {
        return -1;
      }

      this.fill();
    }

    final int n = Math.min(length, this.limit - this.position);
    System.arraycopy(this.pending, this.position, target, offset, n);
    this.position += n;

    return n;
  }

  private void fill() throws IOException {
    this.buffer.reset();

    final int n = this.source.read(this.chunk);

    if (n < 0) {
      this.encryptor.close();
      this.finished = true;
    } else {
      this.encryptor.write(this.chunk, 0, n);
      this.plaintextBytes += n;
    }

    this.takeBuffer();
  }

  private void takeBuffer() {
    this.pending = this.buffer.array();
    this.position = 0;
    this.limit = this.buffer.size();
  }

  @Override
  public void close() throws IOException {
    this.source.close();
  }

  /** A byte array output stream whose array is read in place instead of being copied. */
  private static final class ExposedBuffer extends ByteArrayOutputStream {

    ExposedBuffer() {
      super(CHUNK_SIZE);
    }

    byte[] array() {
      return this.buf;
    }
  }
}
