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
import java.io.PushbackInputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/**
 * A zip of an upstream while it arrives, such as a Go module (RPS-2994) or a NuGet package
 * (RPS-2997). For one without a checksum all that can be told is that it is a zip and that it came
 * to its end: one that breaks off is an {@link UpstreamUnavailableException}.
 */
@SuppressWarnings("java:S4929") // the wrapped stream reads whole blocks already
public final class UpstreamZipInputStream extends FilterInputStream {

  private static final byte[] SIGNATURE = "PK".getBytes(StandardCharsets.US_ASCII);

  private final long length;

  private UpstreamZipInputStream(final InputStream content, final long length) {
    super(new LengthCheckingInputStream(content, length));
    this.length = length;
  }

  /**
   * Looks at the first bytes, so a login page is refused before anything of it was served.
   *
   * @param length The announced length, negative when it is not known
   * @throws IOException when it is not a zip; the stream is closed then
   */
  public static UpstreamZipInputStream open(final InputStream zip, final long length)
      throws IOException {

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

    return new UpstreamZipInputStream(content, length);
  }

  /** The announced length, negative when it is not known. */
  public long length() {
    return this.length;
  }
}
