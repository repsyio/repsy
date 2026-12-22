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
import java.nio.channels.SeekableByteChannel;
import java.util.Objects;

/**
 * A seekable channel read as a stream whose {@link #skip} moves the channel instead of reading
 * through it. Spring serves an HTTP range by skipping to its start, so over a decrypting channel a
 * range decrypts only the segments it covers.
 */
final class SeekableChannelInputStream extends InputStream {

  private final SeekableByteChannel channel;

  SeekableChannelInputStream(final SeekableByteChannel channel) {
    this.channel = channel;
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

    final var buffer = ByteBuffer.wrap(target, offset, length);
    int n = this.channel.read(buffer);

    while (n == 0) {
      n = this.channel.read(buffer);
    }

    return n;
  }

  @Override
  public long skip(final long count) throws IOException {
    if (count <= 0) {
      return 0;
    }

    final long from = this.channel.position();
    final long to = Math.min(this.channel.size(), from + count);

    if (to <= from) {
      return 0;
    }

    this.channel.position(to);

    return to - from;
  }

  @Override
  public void close() throws IOException {
    this.channel.close();
  }
}
