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
import static org.assertj.core.api.Assertions.assertThatIOException;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.SequenceInputStream;
import java.nio.charset.StandardCharsets;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("SpooledResource (RPS-2977)")
class SpooledResourceTest {

  private static final byte[] CONTENT = "the file".getBytes(StandardCharsets.UTF_8);

  private static SpooledResource spooled() throws IOException {
    return SpooledResource.of(new ByteArrayInputStream(CONTENT), "demo-1.0.jar");
  }

  @Test
  @DisplayName("knows the name and length of the file, and gives its bytes")
  void readsBack() throws Exception {
    try (var resource = spooled();
        var in = resource.getInputStream()) {
      assertThat(resource.exists()).isTrue();
      assertThat(resource.isOpen()).isTrue();
      assertThat(resource.contentLength()).isEqualTo(CONTENT.length);
      assertThat(resource.getFilename()).isEqualTo("demo-1.0.jar");
      assertThat(resource.getDescription()).contains("demo-1.0.jar");
      assertThat(in.readAllBytes()).isEqualTo(CONTENT);
    }
  }

  @Test
  @DisplayName("can be read once")
  void isReadOnce() throws Exception {
    try (var resource = spooled()) {
      resource.getInputStream();

      assertThatIllegalStateException().isThrownBy(resource::getInputStream);
    }
  }

  @Test
  @DisplayName("closing it closes the stream nobody read")
  void closesTheStream() throws Exception {
    final var resource = spooled();

    resource.close();

    final var in = resource.getInputStream();
    assertThatIOException().isThrownBy(in::read);
  }

  @Test
  @DisplayName("a source that breaks off is an error, not a short file")
  void brokenSource() {
    final var broken =
        new InputStream() {
          @Override
          public int read() throws IOException {
            throw new IOException("connection reset");
          }
        };
    final var source = new SequenceInputStream(new ByteArrayInputStream(CONTENT), broken);

    assertThatIOException()
        .isThrownBy(() -> SpooledResource.of(source, "demo-1.0.jar"))
        .withMessage("connection reset");
  }

  @Test
  @DisplayName("is equal to itself only")
  void identity() throws Exception {
    try (var resource = spooled();
        var other = spooled()) {
      assertThat(Set.of(resource, other)).hasSize(2).contains(resource, other);
    }
  }
}
