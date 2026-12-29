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
package io.repsy.protocols.shared.storage;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** RPS-2991: a file of an upstream is copied while a client reads it. */
@DisplayName("A spooling stream")
class SpoolingInputStreamTest {

  private static final byte[] CONTENT = "content".getBytes(StandardCharsets.UTF_8);

  private final List<EncryptedTempFile> completed = new ArrayList<>();

  private SpoolingInputStream stream() throws IOException {
    return new SpoolingInputStream(new ByteArrayInputStream(CONTENT), this.completed::add);
  }

  @Test
  @DisplayName("hands over a whole copy once, at the end")
  void handsOverTheCopy() throws Exception {
    try (var stream = this.stream()) {
      assertThat(stream.read()).isEqualTo('c');
      assertThat(stream.skip(2)).isEqualTo(2);
      assertThat(this.completed).isEmpty();
      assertThat(new String(stream.readAllBytes(), StandardCharsets.UTF_8)).isEqualTo("tent");
      assertThat(stream.read()).isEqualTo(-1);
      assertThat(stream.skip(1)).isZero();
      assertThat(stream.markSupported()).isFalse();
    }

    assertThat(this.completed).hasSize(1);
    try (var file = this.completed.getFirst();
        var copy = file.openInputStream()) {
      assertThat(copy.readAllBytes()).isEqualTo(CONTENT);
    }
  }

  @Test
  @DisplayName("leaves nothing behind when it is closed before the end")
  void abandonsAPartialCopy() throws Exception {
    final var stream = this.stream();
    assertThat(stream.read()).isEqualTo('c');
    stream.close();
    stream.close();

    assertThat(this.completed).isEmpty();
  }

  @Test
  @DisplayName("is answered with the announced length, or without one")
  void hasTheAnnouncedLength() throws Exception {
    final var known = StreamedResource.of(new ByteArrayInputStream(CONTENT), CONTENT.length);
    final var unknown = StreamedResource.of(new ByteArrayInputStream(CONTENT), -1);

    assertThat(known.contentLength()).isEqualTo(CONTENT.length);
    assertThat(known).isNotEqualTo(unknown).hasSameHashCodeAs(known);
    assertThat(unknown).isNotInstanceOf(StreamedResource.class);
  }
}
