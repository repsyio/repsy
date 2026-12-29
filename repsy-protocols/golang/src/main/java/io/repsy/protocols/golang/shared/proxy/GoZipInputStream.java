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
package io.repsy.protocols.golang.shared.proxy;

import io.repsy.libs.proxy.upstream.UpstreamUnavailableException;
import java.io.IOException;
import java.io.InputStream;
import java.io.PushbackInputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/**
 * The module zip of an upstream while it arrives (RPS-2994). The GOPROXY protocol has no checksum
 * for it, so all that can be told is that it is a zip and that it came to its end: one that breaks
 * off is an {@link UpstreamUnavailableException}.
 */
public final class GoZipInputStream extends InputStream {

  private static final byte[] SIGNATURE = "PK".getBytes(StandardCharsets.US_ASCII);

  private final InputStream content;
  private final long length;
  private long count;

  private GoZipInputStream(final InputStream content, final long length) {
    this.content = content;
    this.length = length;
  }

  /**
   * Looks at the first bytes, so a login page is refused before anything of it was served.
   *
   * @param length The announced length, negative when it is not known
   * @throws IOException when it is not a zip; the stream is closed then
   */
  static GoZipInputStream open(final InputStream zip, final long length) throws IOException {

    final var content = new PushbackInputStream(zip, SIGNATURE.length);

    try {
      final var start = content.readNBytes(SIGNATURE.length);

      if (!Arrays.equals(start, SIGNATURE)) {
        throw new IOException("The upstream did not answer with a zip");
      }

      content.unread(start);
    } catch (final IOException e) {
      content.close();
      throw e;
    }

    return new GoZipInputStream(content, length);
  }

  /** The announced length, negative when it is not known. */
  public long length() {
    return this.length;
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
      return this.content.read(buffer, offset, size);
    } catch (final IOException e) {
      throw new UpstreamUnavailableException("The upstream broke off", e);
    }
  }

  @Override
  public void close() throws IOException {
    this.content.close();
  }
}
