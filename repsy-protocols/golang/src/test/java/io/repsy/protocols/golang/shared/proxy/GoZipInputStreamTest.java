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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.repsy.libs.proxy.upstream.UpstreamUnavailableException;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

@DisplayName("The module zip of an upstream while it arrives")
class GoZipInputStreamTest {

  private static final byte[] ZIP = "PK-zip-bytes".getBytes(StandardCharsets.US_ASCII);

  @ParameterizedTest
  @ValueSource(longs = {12, -1})
  @DisplayName("a complete zip is handed out whole, with or without an announced length")
  void complete(final long length) throws IOException {
    try (var zip = GoZipInputStream.open(new ByteArrayInputStream(ZIP), length)) {
      assertThat(zip.length()).isEqualTo(length);
      assertThat(zip.read()).isEqualTo('P');
      assertThat(zip.skip(2)).isEqualTo(2);
      assertThat(zip.readAllBytes()).asString(StandardCharsets.US_ASCII).isEqualTo("zip-bytes");
      assertThat(zip.read()).isEqualTo(-1);
    }
  }

  @Test
  @DisplayName("a zip shorter than announced fails at its end")
  void tooShort() throws IOException {
    try (var zip = GoZipInputStream.open(new ByteArrayInputStream(ZIP), 20)) {
      assertThatThrownBy(zip::readAllBytes)
          .isInstanceOf(UpstreamUnavailableException.class)
          .hasMessageContaining("12 of 20");
    }
  }

  @Test
  @DisplayName("an upstream that breaks off is unavailable")
  void breaksOff() throws IOException {
    final var start = new ByteArrayInputStream("PK".getBytes(StandardCharsets.US_ASCII));
    final var failing =
        new InputStream() {
          @Override
          public int read() throws IOException {
            if (start.available() == 0) {
              throw new IOException("Connection reset");
            }
            return start.read();
          }
        };

    try (var zip = GoZipInputStream.open(failing, ZIP.length)) {
      assertThatThrownBy(zip::readAllBytes).isInstanceOf(UpstreamUnavailableException.class);
    }
  }

  @ParameterizedTest
  @ValueSource(strings = {"<html>Sign in</html>", "P", ""})
  @DisplayName("something else than a zip is refused and closed")
  void noZip(final String content) {
    final var closed = new AtomicBoolean();
    final var page =
        new ByteArrayInputStream(content.getBytes(StandardCharsets.US_ASCII)) {
          @Override
          public void close() {
            closed.set(true);
          }
        };

    assertThatThrownBy(() -> GoZipInputStream.open(page, content.length()))
        .isInstanceOf(IOException.class);
    assertThat(closed).isTrue();
  }
}
