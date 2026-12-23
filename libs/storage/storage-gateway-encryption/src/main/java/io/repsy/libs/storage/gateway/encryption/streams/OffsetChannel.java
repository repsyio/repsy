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
import java.nio.channels.ClosedChannelException;
import java.nio.channels.NonWritableChannelException;
import java.nio.channels.SeekableByteChannel;

/**
 * The bytes of a seekable channel after its {@code offset} first bytes, read-only. It is the
 * ciphertext channel of a stored object whose storage reads at any position without reading the
 * bytes before it (a file, or an object store that serves ranges, RPS-2957): a seek of the
 * decryption moves the stored channel, so a range decrypts only the segments it covers and fetches
 * nothing else.
 */
final class OffsetChannel implements SeekableByteChannel {

  private final SeekableByteChannel stored;
  private final long offset;
  private long position;

  OffsetChannel(final SeekableByteChannel stored, final long offset) {
    this.stored = stored;
    this.offset = offset;
  }

  @Override
  public int read(final ByteBuffer target) throws IOException {
    this.checkOpen();

    final long at = this.offset + this.position;

    if (this.stored.position() != at) {
      this.stored.position(at);
    }

    final int n = this.stored.read(target);

    if (n > 0) {
      this.position += n;
    }

    return n;
  }

  @Override
  public long position() throws IOException {
    this.checkOpen();
    return this.position;
  }

  @Override
  public SeekableByteChannel position(final long newPosition) throws IOException {
    this.checkOpen();

    if (newPosition < 0) {
      throw new IllegalArgumentException("A negative position");
    }

    this.position = newPosition;

    return this;
  }

  @Override
  public long size() throws IOException {
    return Math.max(0, this.stored.size() - this.offset);
  }

  @Override
  public int write(final ByteBuffer source) {
    throw new NonWritableChannelException();
  }

  @Override
  public SeekableByteChannel truncate(final long newSize) {
    throw new NonWritableChannelException();
  }

  @Override
  public boolean isOpen() {
    return this.stored.isOpen();
  }

  @Override
  public void close() throws IOException {
    this.stored.close();
  }

  private void checkOpen() throws ClosedChannelException {
    if (!this.stored.isOpen()) {
      throw new ClosedChannelException();
    }
  }
}
