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
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.channels.ClosedChannelException;
import java.nio.channels.NonWritableChannelException;
import java.nio.channels.SeekableByteChannel;
import org.jspecify.annotations.Nullable;
import org.springframework.core.io.Resource;

/**
 * The stored bytes of an object after its {@code offset} first bytes, as a read-only seekable
 * channel, for the seekable decryption of Tink. A forward move skips on the open stream of the
 * resource; a backward move opens the resource again. It is the fallback for storage that reads an
 * object only as a stream: storage that reads it as a seekable channel goes through {@link
 * OffsetChannel} instead (RPS-2957).
 */
final class ResourceChannel implements SeekableByteChannel {

  private static final int READ_SIZE = 64 * 1024;

  private final Resource resource;
  private final long offset;
  private final long size;

  private @Nullable InputStream stream;
  private long streamPosition;
  private long position;
  private boolean open = true;

  /**
   * @param resource the stored object
   * @param offset the bytes in front of the channel's content (the object header)
   * @param resourceSize the stored size of the object
   * @param openStream a stream of the resource already positioned at {@code offset}, or {@code
   *     null}
   */
  ResourceChannel(
      final Resource resource,
      final long offset,
      final long resourceSize,
      final @Nullable InputStream openStream) {
    this.resource = resource;
    this.offset = offset;
    this.size = Math.max(0, resourceSize - offset);
    this.stream = openStream;
  }

  @Override
  public int read(final ByteBuffer target) throws IOException {
    this.checkOpen();

    if (this.position >= this.size) {
      return -1;
    }

    final var in = this.streamAtPosition();
    final var chunk = new byte[Math.min(target.remaining(), READ_SIZE)];
    final int n = in.read(chunk);

    if (n < 0) {
      return -1;
    }

    target.put(chunk, 0, n);
    this.position += n;
    this.streamPosition += n;

    return n;
  }

  private InputStream streamAtPosition() throws IOException {
    final var current = this.stream;

    if (current != null && this.position == this.streamPosition) {
      return current;
    }

    if (current != null && this.position > this.streamPosition) {
      skipFully(current, this.position - this.streamPosition);
      this.streamPosition = this.position;
      return current;
    }

    if (current != null) {
      current.close();
    }

    final var reopened = this.resource.getInputStream();
    this.stream = reopened;
    skipFully(reopened, this.offset + this.position);
    this.streamPosition = this.position;

    return reopened;
  }

  private static void skipFully(final InputStream in, final long count) throws IOException {
    long left = count;

    while (left > 0) {
      final long skipped = in.skip(left);

      if (skipped > 0) {
        left -= skipped;
      } else if (in.read() < 0) {
        return;
      } else {
        left--;
      }
    }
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
    this.checkOpen();
    return this.size;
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
    return this.open;
  }

  @Override
  public void close() throws IOException {
    this.open = false;

    final var current = this.stream;
    this.stream = null;

    if (current != null) {
      current.close();
    }
  }

  private void checkOpen() throws ClosedChannelException {
    if (!this.open) {
      throw new ClosedChannelException();
    }
  }
}
