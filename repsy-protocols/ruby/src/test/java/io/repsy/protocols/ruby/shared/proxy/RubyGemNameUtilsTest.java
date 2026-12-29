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

import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

@DisplayName("The names of gems an upstream is asked for")
class RubyGemNameUtilsTest {

  @ParameterizedTest(name = "{0}")
  @CsvSource({
    "rack-3.1.8.gem, rack",
    "nokogiri-1.16.0-x86_64-linux-gnu.gem, nokogiri",
    "x-2fa-1.0.0.gem, x-2fa x",
    "foo-1.0-x86_64-darwin-20.gem, foo-1.0-x86_64-darwin foo",
  })
  @DisplayName("are every reading of a file name, the longest first")
  void candidates(final String filename, final String names) {
    assertThat(RubyGemNameUtils.candidatesOf(filename)).containsExactly(names.split(" "));
  }

  @ParameterizedTest(name = "{0}")
  @ValueSource(
      strings = {"rack.gem", "rack-1.0.zip", "../rack-1.0.gem", "a/rack-1.0.gem", ".a-1.gem"})
  @DisplayName("are none for something that is not a gem file")
  void noCandidates(final String filename) {
    assertThat(RubyGemNameUtils.candidatesOf(filename)).isEmpty();
  }

  @Test
  @DisplayName("are only a few, however many dashes a file name has")
  void fewCandidates() {
    assertThat(RubyGemNameUtils.candidatesOf("a-1-2-3-4-5-6-7-8-9.gem")).hasSize(5);
  }

  @Test
  @DisplayName("have letters, digits, dots, dashes and underscores")
  void names() {
    assertThat(List.of("rack", "RedCloth", "aws-sdk_v1", "foo.rb", "_"))
        .allMatch(RubyGemNameUtils::isName);
    assertThat(List.of("", ".", "..", "-a", "a b", "a/b", "a%2fb", "a\nb", "a".repeat(256)))
        .noneMatch(RubyGemNameUtils::isName);
  }
}
