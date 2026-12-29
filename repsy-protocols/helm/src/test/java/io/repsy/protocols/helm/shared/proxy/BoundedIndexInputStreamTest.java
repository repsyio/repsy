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
package io.repsy.protocols.helm.shared.proxy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("The limits of an upstream index")
class BoundedIndexInputStreamTest {

  private static BoundedIndexInputStream of(final long limit, final long length) {
    return new BoundedIndexInputStream(
        new ByteArrayInputStream(new byte[] {1, -1, 3}), limit, length);
  }

  @Test
  @DisplayName("an index within the limit is read to its end")
  void complete() throws IOException {
    try (var known = of(3, 3);
        var unknown = of(3, -1)) {
      assertThat(known.read()).isEqualTo(1);
      assertThat(known.read()).isEqualTo(255);
      assertThat(known.readAllBytes()).containsExactly(3);
      assertThat(known.read()).isEqualTo(-1);
      assertThat(unknown.readAllBytes()).hasSize(3);
    }
  }

  @Test
  @DisplayName("an index over the limit is refused")
  void tooLong() throws IOException {
    try (var content = of(2, -1)) {
      assertThatThrownBy(content::readAllBytes).hasMessageContaining("longer than 2 bytes");
    }
  }

  @Test
  @DisplayName("an index shorter than announced is refused")
  void tooShort() throws IOException {
    try (var content = of(10, 5)) {
      assertThatThrownBy(content::readAllBytes).hasMessageContaining("broke off after 3 bytes");
    }
  }
}
