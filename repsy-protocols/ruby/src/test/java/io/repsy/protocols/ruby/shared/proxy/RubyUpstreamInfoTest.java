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

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("The /info file of an upstream")
class RubyUpstreamInfoTest {

  private static final String URL = "https://gems.test";
  private static final String HASH = "a".repeat(64);
  private static final RubyUpstreamInfo INFO =
      new RubyUpstreamInfo(
          "x-2fa",
          URL,
          String.join(
              "\n",
              "---",
              "1.0 rack:>= 1|checksum:" + HASH + ",ruby:>= 3.0",
              "1.0-x86_64-linux |checksum:" + "b".repeat(64),
              "2.0 |ruby:>= 3",
              ""));

  @Test
  @DisplayName("names the version, the platform and the checksum of a file")
  void findsTheGem() {
    assertThat(INFO.findGem("x-2fa-1.0"))
        .contains(new RubyUpstreamGem("x-2fa", URL, "x-2fa-1.0", "sha256:" + HASH));
    assertThat(INFO.findGem("x-2fa-1.0-x86_64-linux").orElseThrow().digest())
        .isEqualTo("sha256:" + "b".repeat(64));
    assertThat(INFO.findGem("x-2fa-2.0").orElseThrow().digest()).isNull();
  }

  @Test
  @DisplayName("knows no version that is only the start of one, nor a file of another gem")
  void absent() {
    assertThat(INFO.findGem("x-2fa-1.0-x86_64")).isEmpty();
    assertThat(INFO.findGem("x-2fa-1")).isEmpty();
    assertThat(INFO.findGem("rack-1.0")).isEmpty();
  }

  @Test
  @DisplayName("is read back from its cached form")
  void cachedForm() {
    assertThat(RubyUpstreamInfo.parse("x-2fa", INFO.toText())).isEqualTo(INFO);
    assertThat(RubyUpstreamInfo.parse("x-2fa", URL))
        .isEqualTo(new RubyUpstreamInfo("x-2fa", URL, ""));
  }
}
