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

import com.google.crypto.tink.subtle.AesGcmHkdfStreaming;
import io.repsy.libs.storage.gateway.encryption.exceptions.EncryptedObjectException;
import java.util.UUID;
import java.util.stream.LongStream;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

class EncryptionAlgorithmTest {

  private static final long MIB = 1L << 20;

  static Stream<Long> plaintextSizes() {
    final long first = MIB - 40 - 16;
    final long next = MIB - 16;

    return Stream.of(
            LongStream.rangeClosed(0, 70).boxed(),
            Stream.of(first - 1, first, first + 1),
            Stream.of(first + next - 1, first + next, first + next + 1),
            Stream.of(3 * MIB, 3 * MIB + 7, 100 * MIB + 3))
        .flatMap(s -> s);
  }

  @ParameterizedTest
  @MethodSource("plaintextSizes")
  @DisplayName("The stored size is Tink's ciphertext size plus the header and maps back exactly")
  void objectSizeMatchesTinkAndMapsBack(final long plaintext) throws Exception {
    final var tink = new AesGcmHkdfStreaming(new byte[32], "HmacSha256", 32, (int) MIB, 0);

    final long objectSize = EncryptionAlgorithm.objectSize(plaintext);

    assertThat(objectSize).isEqualTo(ObjectHeader.LENGTH + tink.expectedCiphertextSize(plaintext));
    assertThat(EncryptionAlgorithm.plaintextSize(objectSize)).isEqualTo(plaintext);
  }

  @Test
  @DisplayName("An object too short to be encrypted has no plaintext")
  void tooShortObjectHasNoPlaintext() {
    assertThat(EncryptionAlgorithm.plaintextSize(0)).isZero();
    assertThat(EncryptionAlgorithm.plaintextSize(ObjectHeader.LENGTH + 55)).isZero();
  }

  @Test
  @DisplayName("An unknown algorithm id is refused")
  void unknownAlgorithmIsRefused() throws Exception {
    assertThat(EncryptionAlgorithm.of(1)).isEqualTo(EncryptionAlgorithm.AES256_GCM_HKDF_1MB);
    assertThatThrownBy(() -> EncryptionAlgorithm.of(2))
        .isInstanceOf(EncryptedObjectException.class);
  }

  @Test
  @DisplayName("A header reads back what was written")
  void headerRoundTrips() throws Exception {
    final var header = new ObjectHeader(1, UUID.randomUUID());

    assertThat(ObjectHeader.parse(header.toBytes())).isEqualTo(header);
  }

  @Test
  @DisplayName("A header with another magic, version or length is refused")
  void malformedHeadersAreRefused() {
    final var bytes = new ObjectHeader(1, UUID.randomUUID()).toBytes();
    final var otherMagic = bytes.clone();
    otherMagic[0] = 'X';
    final var otherVersion = bytes.clone();
    otherVersion[4] = 9;

    assertThatThrownBy(() -> ObjectHeader.parse(otherMagic))
        .isInstanceOf(EncryptedObjectException.class)
        .hasMessageContaining("not encrypted");
    assertThatThrownBy(() -> ObjectHeader.parse(otherVersion))
        .isInstanceOf(EncryptedObjectException.class)
        .hasMessageContaining("version");
    assertThatThrownBy(() -> ObjectHeader.parse(new byte[3]))
        .isInstanceOf(EncryptedObjectException.class)
        .hasMessageContaining("too short");
  }
}
