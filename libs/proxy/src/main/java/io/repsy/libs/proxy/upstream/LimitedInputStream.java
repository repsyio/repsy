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
package io.repsy.libs.proxy.upstream;

import java.io.IOException;
import java.io.InputStream;
import java.util.Objects;

/**
 * A document of an upstream that is read into memory (RPS-2999). It fails once more than the limit
 * arrived, counted after it was decompressed: a small answer must not inflate to fill the memory.
 */
public final class LimitedInputStream extends InputStream {

  private final InputStream content;
  private final long limit;
  private long count;

  /**
   * @param content The document, closed with this stream
   * @param limit The most bytes it may have
   */
  public LimitedInputStream(final InputStream content, final long limit) {
    this.content = content;
    this.limit = limit;
  }

  @Override
  public int read() throws IOException {

    final var single = new byte[1];

    return this.read(single, 0, 1) == -1 ? -1 : Byte.toUnsignedInt(single[0]);
  }

  @Override
  public int read(final byte[] buffer, final int offset, final int length) throws IOException {

    Objects.checkFromIndexSize(offset, length, buffer.length);

    final var read = this.content.read(buffer, offset, length);

    if (read > 0) {
      this.count += read;
    }

    if (this.count > this.limit) {
      throw new IOException("The upstream answered with more than " + this.limit + " bytes");
    }

    return read;
  }

  @Override
  public void close() throws IOException {
    this.content.close();
  }
}
