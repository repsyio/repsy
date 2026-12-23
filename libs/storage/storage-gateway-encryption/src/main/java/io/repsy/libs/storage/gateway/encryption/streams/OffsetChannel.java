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

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.SeekableByteChannel;

/**
 * The bytes of a seekable channel after its {@code offset} first bytes, read-only. It is the
 * ciphertext channel of a stored object whose storage reads at any position without reading the
 * bytes before it (a file, or an object store that serves ranges, RPS-2957): a seek of the
 * decryption moves the stored channel, so a range decrypts only the segments it covers and fetches
 * nothing else.
 */
final class OffsetChannel extends ReadOnlyChannel {

  private final SeekableByteChannel stored;
  private final long offset;

  OffsetChannel(final SeekableByteChannel stored, final long offset) {
    this.stored = stored;
    this.offset = offset;
  }

  @Override
  public int read(final ByteBuffer target) throws IOException {
    this.checkOpen();

    final long storedPosition = this.offset + this.at();

    if (this.stored.position() != storedPosition) {
      this.stored.position(storedPosition);
    }

    final int n = this.stored.read(target);

    if (n > 0) {
      this.advance(n);
    }

    return n;
  }

  @Override
  public long size() throws IOException {
    return Math.max(0, this.stored.size() - this.offset);
  }

  @Override
  public boolean isOpen() {
    return this.stored.isOpen();
  }

  @Override
  public void close() throws IOException {
    this.stored.close();
  }
}
