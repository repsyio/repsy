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
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("A document of an upstream that is read into memory")
class LimitedInputStreamTest {

  private static final byte[] DOCUMENT = {1, 2, 3, (byte) 0xff};

  private static LimitedInputStream open(final long limit) {
    return new LimitedInputStream(new ByteArrayInputStream(DOCUMENT), limit);
  }

  @Test
  @DisplayName("one of exactly the limit is read to its end")
  void readsUpToTheLimit() throws IOException {
    try (var content = open(DOCUMENT.length)) {
      assertThat(content.readAllBytes()).isEqualTo(DOCUMENT);
      assertThat(content.read()).isEqualTo(-1);
    }
  }

  @Test
  @DisplayName("one that is larger fails")
  void refusesMoreThanTheLimit() throws IOException {
    try (var content = open(DOCUMENT.length - 1L)) {
      assertThatThrownBy(content::readAllBytes)
          .isInstanceOf(IOException.class)
          .hasMessageContaining("more than 3 bytes");
    }
  }

  @Test
  @DisplayName("what is read byte by byte or skipped counts too")
  void countsEveryByte() throws IOException {
    try (var content = open(DOCUMENT.length - 1L)) {
      assertThat(content.read()).isEqualTo(1);
      assertThat(content.skip(2)).isEqualTo(2);
      assertThatThrownBy(content::read).isInstanceOf(IOException.class);
    }
  }

  @Test
  @DisplayName("closing it closes the answer of the upstream")
  void closesTheContent() throws IOException {
    final var closed = new AtomicBoolean();
    final var body =
        new ByteArrayInputStream(DOCUMENT) {
          @Override
          public void close() {
            closed.set(true);
          }
        };

    new LimitedInputStream(body, 1).close();

    assertThat(closed).isTrue();
  }
}
