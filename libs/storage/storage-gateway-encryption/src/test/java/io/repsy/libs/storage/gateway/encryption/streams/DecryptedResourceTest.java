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
package io.repsy.libs.storage.gateway.encryption.streams;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.repsy.libs.storage.gateway.encryption.exceptions.EncryptedObjectException;
import io.repsy.libs.storage.gateway.encryption.format.EncryptionAlgorithm;
import io.repsy.libs.storage.gateway.encryption.strategies.InMemoryRepoKeyProvider;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.Arrays;
import java.util.Random;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** RPS-2957: a range of an encrypted object fetches only the ciphertext segments that cover it. */
@DisplayName("Decrypted resource")
class DecryptedResourceTest {

  private static final int MIB = 1 << 20;
  private static final int SIZE = 16 * MIB + 321;

  private final InMemoryRepoKeyProvider keys = new InMemoryRepoKeyProvider();
  private final byte[] content = random(SIZE);

  private static byte[] random(final int size) {
    final var bytes = new byte[size];
    new Random(size).nextBytes(bytes);
    return bytes;
  }

  private byte[] encrypt(final byte[] plaintext) throws IOException {
    final var key = this.keys.getCurrentKey(UUID.randomUUID());

    try (final var in =
        new EncryptingInputStream(
            new ByteArrayInputStream(plaintext), key, EncryptionAlgorithm.AES256_GCM_HKDF_1MB)) {
      return in.readAllBytes();
    }
  }

  private byte[] readRange(final DecryptedResource resource, final long start, final int length)
      throws IOException {
    try (final var in = resource.getInputStream()) {
      assertThat(in.skip(start)).isEqualTo(start);
      return in.readNBytes(length);
    }
  }

  @Test
  @DisplayName("the last MiB of a seekable object fetches its two last segments, not the object")
  void lastMibFetchesItsSegments() throws IOException {
    final var stored = new CountingResource(this.encrypt(this.content), true);
    final var resource = new DecryptedResource(stored, this.keys, "big.bin");

    final var range = this.readRange(resource, SIZE - MIB, MIB);

    assertThat(range).isEqualTo(Arrays.copyOfRange(this.content, SIZE - MIB, SIZE));
    // the object header, Tink's header and at most two segments of 1 MiB
    assertThat(stored.fetched()).isGreaterThan(MIB).isLessThanOrEqualTo(2L * MIB + 62);
  }

  @Test
  @DisplayName("a range of an object read only as a stream reads through the bytes before it")
  void streamOnlyObjectReadsThrough() throws IOException {
    final var stored = new CountingResource(this.encrypt(this.content), false);
    final var resource = new DecryptedResource(stored, this.keys, "big.bin");

    final var range = this.readRange(resource, SIZE - MIB, MIB);

    assertThat(range).isEqualTo(Arrays.copyOfRange(this.content, SIZE - MIB, SIZE));
    assertThat(stored.fetched()).isGreaterThan(SIZE - (long) MIB);
  }

  @ParameterizedTest(name = "seekable: {0}")
  @ValueSource(booleans = {true, false})
  @DisplayName("a whole read answers the plaintext")
  void wholeReadAnswersPlaintext(final boolean seekable) throws IOException {
    final var stored = new CountingResource(this.encrypt(this.content), seekable);
    final var resource = new DecryptedResource(stored, this.keys, "big.bin");

    try (final var in = resource.getInputStream()) {
      assertThat(in.readAllBytes()).isEqualTo(this.content);
    }

    assertThat(resource.contentLength()).isEqualTo(SIZE);
  }

  @ParameterizedTest(name = "seekable: {0}")
  @ValueSource(booleans = {true, false})
  @DisplayName("an object shorter than a header is refused")
  void shortObjectIsRefused(final boolean seekable) {
    final var resource =
        new DecryptedResource(new CountingResource(new byte[5], seekable), this.keys, "s");

    assertThatThrownBy(resource::getInputStream)
        .isInstanceOf(EncryptedObjectException.class)
        .hasMessageContaining("too short");
  }
}
