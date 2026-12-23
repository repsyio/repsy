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

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.channels.ClosedChannelException;
import java.nio.channels.NonWritableChannelException;
import java.nio.channels.ReadableByteChannel;
import java.nio.channels.SeekableByteChannel;
import java.util.concurrent.atomic.AtomicLong;
import org.springframework.core.io.AbstractResource;

/**
 * Stored bytes in memory that count how many of them are read: as a seekable channel (a file, or an
 * object store that serves ranges) or, with {@code seekable} false, only as a stream.
 */
final class CountingResource extends AbstractResource {

  private final byte[] bytes;
  private final boolean seekable;
  private final AtomicLong fetched = new AtomicLong();

  CountingResource(final byte[] bytes, final boolean seekable) {
    this.bytes = bytes;
    this.seekable = seekable;
  }

  /** The stored bytes read so far. */
  long fetched() {
    return this.fetched.get();
  }

  @Override
  public long contentLength() {
    return this.bytes.length;
  }

  @Override
  public String getDescription() {
    return "counting resource";
  }

  @Override
  public InputStream getInputStream() {
    return new ByteArrayInputStream(this.bytes) {
      @Override
      public synchronized int read(final byte[] target, final int offset, final int length) {
        final int n = super.read(target, offset, length);
        CountingResource.this.fetched.addAndGet(Math.max(0, n));
        return n;
      }

      @Override
      public synchronized int read() {
        final int b = super.read();
        CountingResource.this.fetched.addAndGet(b < 0 ? 0 : 1);
        return b;
      }

      @Override
      public synchronized long skip(final long count) {
        // a stream of an object store reads through what it skips
        final long skipped = super.skip(count);
        CountingResource.this.fetched.addAndGet(skipped);
        return skipped;
      }
    };
  }

  @Override
  public ReadableByteChannel readableChannel() throws IOException {
    return this.seekable ? new Channel() : super.readableChannel();
  }

  private final class Channel implements SeekableByteChannel {

    private long position;
    private boolean open = true;

    @Override
    public int read(final ByteBuffer target) throws IOException {
      if (!this.open) {
        throw new ClosedChannelException();
      }

      final var all = CountingResource.this.bytes;

      if (this.position >= all.length) {
        return -1;
      }

      final int n = (int) Math.min(target.remaining(), all.length - this.position);
      target.put(all, (int) this.position, n);
      this.position += n;
      CountingResource.this.fetched.addAndGet(n);

      return n;
    }

    @Override
    public long position() {
      return this.position;
    }

    @Override
    public SeekableByteChannel position(final long newPosition) {
      this.position = newPosition;
      return this;
    }

    @Override
    public long size() {
      return CountingResource.this.bytes.length;
    }

    @Override
    public int write(final ByteBuffer source) {
      throw new NonWritableChannelException();
    }

    @Override
    public SeekableByteChannel truncate(final long size) {
      throw new NonWritableChannelException();
    }

    @Override
    public boolean isOpen() {
      return this.open;
    }

    @Override
    public void close() {
      this.open = false;
    }
  }
}
