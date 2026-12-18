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
package io.repsy.os.shared.sso.utils;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

@DisplayName("SsoUsernameUtils")
class SsoUsernameUtilsTest {

  @ParameterizedTest(name = "{0} / {1} -> {2}")
  @CsvSource(
      delimiter = '|',
      nullValues = "null",
      value = {
        "Ada.Lovelace   | ada@example.com           | ada-lovelace",
        "null           | Grace.Hopper@example.com  | grace-hopper",
        "'  '           | linus_t@example.com       | linus_t",
        "--x--          | x@example.com             | x-user",
        "null           | @example.com              | user",
        "..             | z@example.com             | user",
        "abcdefghijklmnopqrstuvwxyz | a@example.com | abcdefghijklmnopqrstuv",
        "abcdefghijklmnopqrstu-wxyz | a@example.com | abcdefghijklmnopqrstu"
      })
  @DisplayName("the base name follows the OS username rules")
  void baseFollowsTheRules(final String preferred, final String email, final String expected) {
    assertThat(SsoUsernameUtils.base(preferred, email)).isEqualTo(expected);
  }

  @Test
  @DisplayName("the first candidate is the base, the next ones carry a suffix within 25 characters")
  void candidatesCarryASuffix() {
    final var base = SsoUsernameUtils.base("abcdefghijklmnopqrstuvwxyz", "a@b.c");

    assertThat(SsoUsernameUtils.candidate("ada", 1)).isEqualTo("ada");
    assertThat(SsoUsernameUtils.candidate("ada", 2)).isEqualTo("ada-2");
    assertThat(SsoUsernameUtils.candidate(base, SsoUsernameUtils.MAX_CANDIDATES)).hasSize(25);
  }
}
