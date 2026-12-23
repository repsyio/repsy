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
package io.repsy.libs.storage.gateway.encryption.format;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.repsy.libs.storage.core.exceptions.InvalidStoragePathException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

@DisplayName("Path segment cipher")
class PathSegmentCipherTest {

  private static final String PARENT = "com/acme/billing";

  private final PathSegmentCipher cipher = new PathSegmentCipher(key(1));

  private static byte[] key(final int fill) {
    final var key = new byte[32];
    Arrays.fill(key, (byte) fill);
    return key;
  }

  @ParameterizedTest
  @ValueSource(strings = {"a", "1.2.0", "billing-1.2.0.jar", "sha256:abc", "ünïcødé", "@scope"})
  @DisplayName("A name round trips and its stored name is unpadded base64url")
  void roundTrips(final String name) {
    final var stored = this.cipher.encrypt(name, PARENT);

    assertThat(stored).matches("[A-Za-z0-9_-]+").doesNotContain(name);
    assertThat(this.cipher.decrypt(stored, PARENT)).contains(name);
    assertThat(stored)
        .hasSize(
            (int) PathSegmentCipher.encodedLength(name.getBytes(StandardCharsets.UTF_8).length));
  }

  @Test
  @DisplayName("The same name, parent and key give the same stored name")
  void isDeterministic() {
    assertThat(new PathSegmentCipher(key(1)).encrypt("1.2.0", PARENT))
        .isEqualTo(this.cipher.encrypt("1.2.0", PARENT));
  }

  @Test
  @DisplayName("Another parent or another key gives another stored name, which does not decrypt")
  void parentAndKeyBindTheName() {
    final var stored = this.cipher.encrypt("1.2.0", PARENT);
    final var other = new PathSegmentCipher(key(2));

    assertThat(this.cipher.encrypt("1.2.0", "com/acme/other")).isNotEqualTo(stored);
    assertThat(other.encrypt("1.2.0", PARENT)).isNotEqualTo(stored);
    assertThat(this.cipher.decrypt(stored, "com/acme/other")).isEmpty();
    assertThat(other.decrypt(stored, PARENT)).isEmpty();
  }

  @ParameterizedTest
  @ValueSource(strings = {"billing-1.2.0.jar", "!!!", "QUJD", "", "a"})
  @DisplayName("A name that is not a stored name does not decrypt")
  void foreignNamesDoNotDecrypt(final String name) {
    assertThat(this.cipher.decrypt(name, PARENT)).isEmpty();
  }

  @Test
  @DisplayName("The longest name fits the file name limit and a longer one is refused")
  void lengthIsCapped() {
    final var longest = "x".repeat(PathSegmentCipher.MAX_NAME_LENGTH);
    final var tooLong = longest + "x";

    assertThat(PathSegmentCipher.encodedLength(PathSegmentCipher.MAX_NAME_LENGTH))
        .isEqualTo(PathSegmentCipher.MAX_SEGMENT_LENGTH);
    assertThat(PathSegmentCipher.encodedLength(PathSegmentCipher.MAX_NAME_LENGTH + 1L))
        .isGreaterThan(PathSegmentCipher.MAX_SEGMENT_LENGTH);
    assertThat(this.cipher.encrypt(longest, PARENT)).hasSize(PathSegmentCipher.MAX_SEGMENT_LENGTH);
    assertThatThrownBy(() -> this.cipher.encrypt(tooLong, PARENT))
        .isInstanceOf(InvalidStoragePathException.class)
        .hasMessageContaining("176 bytes");
  }

  @Test
  @DisplayName("The growth of a name is 16 bytes of SIV plus a third for the encoding")
  void growth() {
    assertThat(PathSegmentCipher.encodedLength(0)).isEqualTo(22);
    assertThat(PathSegmentCipher.encodedLength(20)).isEqualTo(48);
    assertThat(PathSegmentCipher.encodedLength(64)).isEqualTo(107);
  }
}
