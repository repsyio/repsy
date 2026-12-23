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

/** A seekable channel that only reads: it keeps the position and refuses every write. */
abstract class ReadOnlyChannel implements SeekableByteChannel {

  private long position;

  /** The position, without the open check of {@link #position()}. */
  protected final long at() {
    return this.position;
  }

  /** Moves the position past {@code count} bytes that were read. */
  protected final void advance(final long count) {
    this.position += count;
  }

  @Override
  public final long position() throws IOException {
    this.checkOpen();
    return this.position;
  }

  @Override
  public final SeekableByteChannel position(final long newPosition) throws IOException {
    this.checkOpen();

    if (newPosition < 0) {
      throw new IllegalArgumentException("A negative position");
    }

    this.position = newPosition;

    return this;
  }

  @Override
  public final int write(final ByteBuffer source) {
    throw new NonWritableChannelException();
  }

  @Override
  public final SeekableByteChannel truncate(final long newSize) {
    throw new NonWritableChannelException();
  }

  protected final void checkOpen() throws ClosedChannelException {
    if (!this.isOpen()) {
      throw new ClosedChannelException();
    }
  }
}
