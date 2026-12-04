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
package io.repsy.os.server.security.scan.sbom.dtos;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("PublishedSbomCandidate")
class PublishedSbomCandidateTest {

  private static PublishedSbomCandidate candidate(
      final String version, final byte[] bytes, final String origin) {
    return new PublishedSbomCandidate(List.of(version), bytes, origin);
  }

  @Test
  @DisplayName("two candidates with the same versions, bytes and origin are equal")
  void equalByContent() {
    final var first = candidate("1.0", new byte[] {1, 2}, "a");
    final var second = candidate("1.0", new byte[] {1, 2}, "a");

    assertThat(first).isEqualTo(second).hasSameHashCodeAs(second);
  }

  @Test
  @DisplayName("a different version, file or origin makes another candidate")
  void differentContent() {
    final var base = candidate("1.0", new byte[] {1, 2}, "a");

    assertThat(base)
        .isNotEqualTo(candidate("2.0", new byte[] {1, 2}, "a"))
        .isNotEqualTo(candidate("1.0", new byte[] {1, 3}, "a"))
        .isNotEqualTo(candidate("1.0", new byte[] {1, 2}, "b"));
  }

  @Test
  @DisplayName("an object of another type is never equal to a candidate")
  void anotherType() {
    final Object other = new Object();

    assertThat(candidate("1.0", new byte[] {1, 2}, "a").equals(other)).isFalse();
  }

  @Test
  @DisplayName("the text names the size of the file, not its bytes")
  void text() {
    assertThat(candidate("1.0", new byte[] {1, 2}, "a"))
        .hasToString("PublishedSbomCandidate[versions=[1.0], bytes=2 bytes, origin=a]");
  }
}
