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
import java.io.IOException;
import java.io.InputStream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("A body of an upstream without a checksum")
class LengthCheckingInputStreamTest {

  private static final byte[] BODY = {1, 2, 3, 4};

  private static LengthCheckingInputStream open(final long length) {
    return new LengthCheckingInputStream(new ByteArrayInputStream(BODY), length);
  }

  @Test
  @DisplayName("ends when all of it arrived, or when no length was announced")
  void complete() throws IOException {
    assertThat(open(4).readAllBytes()).isEqualTo(BODY);
    assertThat(open(-1).readAllBytes()).isEqualTo(BODY);
  }

  @Test
  @DisplayName("counts the bytes that are read alone and the ones that are skipped")
  void singleAndSkipped() throws IOException {
    final var body = open(4);

    assertThat(body.read()).isEqualTo(1);
    assertThat(body.skip(2)).isEqualTo(2);
    assertThat(body.read()).isEqualTo(4);
    assertThat(body.read()).isEqualTo(-1);
    assertThat(body.markSupported()).isFalse();
  }

  @Test
  @DisplayName("fails when it ends early")
  void tooShort() {
    final var body = open(5);

    assertThatThrownBy(body::readAllBytes)
        .isInstanceOf(UpstreamUnavailableException.class)
        .hasMessage("The upstream sent 4 of 5 bytes");
  }

  @Test
  @DisplayName("fails as an upstream that is not available when it breaks off")
  void brokenOff() {
    final var body =
        new LengthCheckingInputStream(
            new InputStream() {
              @Override
              public int read() throws IOException {
                throw new IOException("reset");
              }
            },
            5);

    assertThatThrownBy(body::read).isInstanceOf(UpstreamUnavailableException.class);
  }
}
