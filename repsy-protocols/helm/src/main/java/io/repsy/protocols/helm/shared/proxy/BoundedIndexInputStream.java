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
package io.repsy.protocols.helm.shared.proxy;

import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;

/**
 * Fails when an index is longer than a limit, or shorter than its announced length: YAML that
 * breaks off between two charts still looks complete, and the HTTP client does not notice it on an
 * HTTP/2 connection.
 */
final class BoundedIndexInputStream extends FilterInputStream {

  private final long limit;
  private final long length;
  private long count;

  /**
   * @param limit The most bytes to read
   * @param length The announced length, negative when it is not known
   */
  BoundedIndexInputStream(final InputStream content, final long limit, final long length) {
    super(content);
    this.limit = limit;
    this.length = length;
  }

  @Override
  public int read() throws IOException {

    final var single = new byte[1];

    return this.read(single, 0, 1) == -1 ? -1 : Byte.toUnsignedInt(single[0]);
  }

  @Override
  public int read(final byte[] buffer, final int offset, final int size) throws IOException {

    final var read = super.read(buffer, offset, size);

    if (read == -1) {
      this.checkEnd();
      return -1;
    }

    this.count += read;

    if (this.count > this.limit) {
      throw new IOException("The index is longer than " + this.limit + " bytes");
    }

    return read;
  }

  private void checkEnd() throws IOException {
    if (this.length >= 0 && this.count < this.length) {
      throw new IOException("The index broke off after " + this.count + " bytes");
    }
  }
}
