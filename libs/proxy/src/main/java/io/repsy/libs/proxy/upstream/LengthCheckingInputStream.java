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

import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;

/**
 * A body of an upstream that has no checksum: its end is only reported when all of the announced
 * length arrived (RPS-2998). One that breaks off is an {@link UpstreamUnavailableException}.
 */
public final class LengthCheckingInputStream extends FilterInputStream {

  private final long length;
  private long count;

  /**
   * @param length The announced length, negative when it is not known
   */
  public LengthCheckingInputStream(final InputStream content, final long length) {
    super(content);
    this.length = length;
  }

  @Override
  public int read() throws IOException {

    final var single = new byte[1];

    return this.read(single, 0, 1) == -1 ? -1 : Byte.toUnsignedInt(single[0]);
  }

  @Override
  public int read(final byte[] buffer, final int offset, final int size) throws IOException {

    final var read = this.readUpstream(buffer, offset, size);

    if (read > 0) {
      this.count += read;
    }

    if (read == -1 && this.length >= 0 && this.count != this.length) {
      throw new UpstreamUnavailableException(
          "The upstream sent " + this.count + " of " + this.length + " bytes");
    }

    return read;
  }

  private int readUpstream(final byte[] buffer, final int offset, final int size)
      throws UpstreamUnavailableException {

    try {
      return super.read(buffer, offset, size);
    } catch (final IOException e) {
      throw new UpstreamUnavailableException("The upstream broke off", e);
    }
  }

  @Override
  public long skip(final long count) throws IOException {

    final var skipped = super.skip(count);
    this.count += skipped;

    return skipped;
  }

  @Override
  public boolean markSupported() {
    return false;
  }
}
