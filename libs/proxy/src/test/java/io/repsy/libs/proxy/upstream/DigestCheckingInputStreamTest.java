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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Locale;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** RPS-2991: a blob of an upstream is checked while it is read. */
@DisplayName("A digest checking stream")
class DigestCheckingInputStreamTest {

  private static final byte[] CONTENT = "content".getBytes(StandardCharsets.UTF_8);
  private static final String DIGEST = "sha256:" + sha256Hex(CONTENT);
  private static final String WRONG = "sha256:" + "0".repeat(64);

  private static InputStream stream(final String digest, final long length) {
    return new DigestCheckingInputStream(new ByteArrayInputStream(CONTENT), digest, length);
  }

  @Test
  @DisplayName("passes matching content on, whatever way it is read")
  void passesMatchingContent() throws Exception {
    final var sha512 =
        "sha512:" + HexFormat.of().formatHex(MessageDigest.getInstance("SHA-512").digest(CONTENT));

    try (var known = stream(DIGEST.toUpperCase(Locale.ROOT).replace("SHA", "sha"), CONTENT.length);
        var unknown = stream(sha512, -1);
        var mixed = stream(DIGEST, -1)) {
      assertThat(known.readAllBytes()).isEqualTo(CONTENT);
      assertThat(unknown.readAllBytes()).isEqualTo(CONTENT);
      assertThat(mixed.read()).isEqualTo('c');
      assertThat(mixed.skip(100)).isEqualTo(CONTENT.length - 1L);
      assertThat(mixed.read()).isEqualTo(-1);
      assertThat(mixed.markSupported()).isFalse();
    }
  }

  @Test
  @DisplayName("withholds the last bytes of a wrong blob of known length")
  void withholdsTheLastBytes() throws Exception {
    try (var stream = stream(WRONG, CONTENT.length)) {
      final var buffer = new byte[CONTENT.length];

      assertThat(stream.read(buffer, 0, CONTENT.length - 1)).isEqualTo(CONTENT.length - 1);
      assertThatThrownBy(stream::read).isInstanceOf(DigestMismatchException.class);
      assertThatThrownBy(stream::read).isInstanceOf(DigestMismatchException.class);
    }
  }

  @Test
  @DisplayName("refuses content longer than announced, and wrong content of unknown length")
  void refusesOtherMismatches() throws Exception {
    try (var longer = stream(DIGEST, 3);
        var unknown = stream(WRONG, -1)) {
      assertThatThrownBy(longer::readAllBytes).isInstanceOf(DigestMismatchException.class);
      assertThatThrownBy(unknown::readAllBytes).isInstanceOf(DigestMismatchException.class);
    }
  }

  @Test
  @DisplayName("says that the upstream is unavailable when it breaks off")
  void breaksOff() throws Exception {
    final var broken = InputStream.nullInputStream();
    broken.close();

    try (var stream = new DigestCheckingInputStream(broken, DIGEST, -1)) {
      assertThatThrownBy(stream::read).isInstanceOf(UpstreamUnavailableException.class);
    }
  }

  @Test
  @DisplayName("does not start for an algorithm nobody supports")
  void needsASupportedAlgorithm() {
    assertThatThrownBy(() -> stream("nope:00", -1)).isInstanceOf(IllegalArgumentException.class);
  }

  private static String sha256Hex(final byte[] content) {
    try {
      return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content));
    } catch (final NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }
}
