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
package io.repsy.protocols.docker.shared.proxy;

import io.repsy.libs.proxy.upstream.UpstreamUnavailableException;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Map;

/**
 * Hashes a blob while it is read and fails unless it matches its digest (RPS-2991). With a known
 * length the check runs before the last bytes are handed out, so a reader of a wrong blob never
 * gets a complete one. An upstream that breaks off is an {@link UpstreamUnavailableException}.
 */
final class DigestCheckingInputStream extends FilterInputStream {

  private static final Map<String, String> JAVA_ALGORITHMS =
      Map.of("sha256", "SHA-256", "sha512", "SHA-512");
  private static final int SKIP_BUFFER_SIZE = 8192;

  private final DigestInputStream hashing;
  private final String digest;
  private final long length;
  private long hashed;
  private boolean checked;
  private boolean matched;

  /**
   * @param digest The expected digest, {@code sha256:} or {@code sha512:}
   * @param length The length of the content, negative when it is not known
   */
  DigestCheckingInputStream(final InputStream content, final String digest, final long length) {

    final var source = new DigestInputStream(content, messageDigestOf(digest));

    super(source);
    this.hashing = source;
    this.digest = digest;
    this.length = length;
  }

  private static MessageDigest messageDigestOf(final String digest) {

    final var algorithm = digest.substring(0, digest.indexOf(':')).toLowerCase(Locale.ROOT);

    try {
      return MessageDigest.getInstance(JAVA_ALGORITHMS.getOrDefault(algorithm, algorithm));
    } catch (final NoSuchAlgorithmException e) {
      throw new IllegalArgumentException("Not a supported digest: " + digest, e);
    }
  }

  @Override
  public int read() throws IOException {

    final var single = new byte[1];

    return this.read(single, 0, 1) == -1 ? -1 : Byte.toUnsignedInt(single[0]);
  }

  @Override
  public int read(final byte[] buffer, final int offset, final int count) throws IOException {

    final var read = this.readUpstream(buffer, offset, count);

    if (read > 0) {
      this.hashed += read;
    }

    if (read == -1 || (this.length >= 0 && this.hashed >= this.length)) {
      this.check();
    }

    return read;
  }

  private int readUpstream(final byte[] buffer, final int offset, final int count)
      throws UpstreamUnavailableException {

    try {
      return super.read(buffer, offset, count);
    } catch (final IOException e) {
      throw new UpstreamUnavailableException("The upstream broke off", e);
    }
  }

  /** Skipped bytes are read, or the digest would miss them. */
  @Override
  public long skip(final long count) throws IOException {

    final var buffer = new byte[SKIP_BUFFER_SIZE];
    long skipped = 0;

    while (skipped < count) {
      final var read = this.read(buffer, 0, (int) Math.min(buffer.length, count - skipped));

      if (read == -1) {
        break;
      }

      skipped += read;
    }

    return skipped;
  }

  @Override
  public boolean markSupported() {
    return false;
  }

  /** Every read at the end repeats the outcome, so a mismatch is never followed by a clean end. */
  private void check() throws DigestMismatchException {

    if (!this.checked) {
      final var expected = this.digest.substring(this.digest.indexOf(':') + 1);
      final var actual = HexFormat.of().formatHex(this.hashing.getMessageDigest().digest());

      this.checked = true;
      this.matched = actual.equalsIgnoreCase(expected);
    }

    if (!this.matched || (this.length >= 0 && this.hashed > this.length)) {
      throw new DigestMismatchException(this.digest);
    }
  }
}
