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
package io.repsy.protocols.ruby.shared.proxy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import org.apache.commons.codec.digest.DigestUtils;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.InputStreamResource;
import org.springframework.core.io.Resource;

@DisplayName("The /versions file of a proxy repository")
class RubyVersionsMergerTest {

  private static final String HEADER = "created_at: 2026-01-01T00:00:00Z\n---\n";
  private static final String FIRST = HEADER + "rack 1.0 aa\nmine 9.0 bb\nrack 1.0,2.0 cc\n";
  private static final String SECOND = "---\nrack 3.0 dd\nrake 1.0 ee\n";

  private final RubyVersionsMerger merger =
      RubyVersionsMerger.of(List.of("mine", "yanked"), "created_at: now\n---\nmine 1.0 ff\n");

  private static Resource resource(final String content) {
    return new ByteArrayResource(content.getBytes(StandardCharsets.UTF_8));
  }

  private String merged(final String... files) throws IOException {
    final var resources = List.of(files).stream().map(RubyVersionsMergerTest::resource).toList();
    return this.merger.merge(resources).content().getContentAsString(StandardCharsets.UTF_8);
  }

  @Test
  @DisplayName("has the gems of the repository first and hides their names upstream")
  void ownGemsAreNotMixed() throws IOException {
    assertThat(this.merged(FIRST + "yanked 1.0 gg\n"))
        .isEqualTo(HEADER + "mine 1.0 ff\nrack 1.0 aa\nrack 1.0,2.0 cc\n");
  }

  @Test
  @DisplayName("takes a gem from the first upstream that has it")
  void firstUpstreamWins() throws IOException {
    assertThat(this.merged(FIRST, SECOND))
        .isEqualTo(HEADER + "mine 1.0 ff\nrack 1.0 aa\nrack 1.0,2.0 cc\nrake 1.0 ee\n");
  }

  @Test
  @DisplayName("leaves out what is no line of a gem, and ends every line")
  void oddLines() throws IOException {
    assertThat(this.merged("---\n\nnospace\n../up 1.0 aa\n- 1 bb\nrack 1.0 cc"))
        .isEqualTo("---\nmine 1.0 ff\nrack 1.0 cc\n");
    assertThat(this.merged("")).isEqualTo("---\nmine 1.0 ff\n");
  }

  @Test
  @DisplayName("grows at its end when an upstream appends to its file")
  void growsAtItsEnd() throws IOException {
    assertThat(this.merged(FIRST + "new 1.0 hh\n")).startsWith(this.merged(FIRST));
  }

  @Test
  @DisplayName("has the digests and the length of what is served")
  void digests() throws IOException {
    final var index = this.merger.merge(List.of(resource(FIRST), resource(SECOND)));
    final var served = index.content().getContentAsByteArray();

    assertThat(index.content().contentLength()).isEqualTo(served.length);
    assertThat(index.digests())
        .isEqualTo(
            new RubyVersionsIndex.Digests(
                DigestUtils.md5Hex(served),
                Base64.getEncoder().encodeToString(DigestUtils.sha256(served))));
    assertThat(index.content()).isEqualTo(index.content()).isNotEqualTo(resource(FIRST));
    assertThat(index.content().getDescription()).isNotBlank();
    assertThat(index.content().hashCode()).isNotZero();
  }

  @Test
  @DisplayName("can be read a byte at a time and skipped into")
  void smallReads() throws IOException {
    final var all = this.merged(FIRST);

    try (var content = this.merger.merge(List.of(resource(FIRST))).content().getInputStream()) {
      assertThat(content.read()).isEqualTo('c');
      content.skipNBytes(all.length() - 3L);
      assertThat(content.read()).isEqualTo('c');
      assertThat(content.read()).isEqualTo('\n');
      assertThat(content.read()).isEqualTo(-1);
    }
  }

  @Test
  @DisplayName("is passed on without digests while a file of an upstream arrives, and closes it")
  void whileRead() throws IOException {
    final var closed = new ArrayList<String>();
    final var index =
        this.merger.mergeWhileRead(
            List.of(
                new InputStreamResource(closing(FIRST, closed)),
                new InputStreamResource(closing(SECOND, closed))));

    assertThat(index.digests()).isNull();
    try (var content = index.content().getInputStream()) {
      assertThat(new String(content.readAllBytes(), StandardCharsets.UTF_8))
          .isEqualTo(this.merged(FIRST, SECOND));
    }
    assertThat(closed).containsExactly(FIRST, SECOND);
  }

  @Test
  @DisplayName("closes what it opened when a file cannot be read, also when that fails")
  void closesOnFailure() {
    final var closed = new ArrayList<String>();
    final var files =
        List.<Resource>of(
            new InputStreamResource(closing(FIRST, closed)),
            new InputStreamResource(failingToClose()),
            new ByteArrayResource(new byte[0]) {
              @Override
              public InputStream getInputStream() throws IOException {
                throw new IOException("gone");
              }
            });

    assertThatThrownBy(() -> this.merger.mergeWhileRead(files)).isInstanceOf(IOException.class);
    assertThat(closed).containsExactly(FIRST);
  }

  private static InputStream closing(final String content, final List<String> closed) {
    return new ByteArrayInputStream(content.getBytes(StandardCharsets.UTF_8)) {
      @Override
      public void close() {
        closed.add(content);
      }
    };
  }

  private static InputStream failingToClose() {
    return new ByteArrayInputStream(new byte[0]) {
      @Override
      public void close() throws IOException {
        throw new IOException("close");
      }
    };
  }
}
