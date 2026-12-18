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
package io.repsy.os.shared.crypto;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("SecretCipherService")
class SecretCipherServiceTest {

  private static final String KEY = "rvK/9hTFGOLTeYSBALRxl4zjxdlW/NxHacLIN4fGCJM=";

  private static SecretCipherService cipher(final Map<String, String> keys) {
    return new SecretCipherService(new CryptoProperties(keys));
  }

  @Test
  @DisplayName("a value encrypted with a key id is v1:<keyId>: and decrypts to itself")
  void roundTrip() {
    final var service = cipher(Map.of("sso", KEY));
    final var stored = service.encrypt("sso", "s3cret");

    assertThat(stored).startsWith("v1:sso:").doesNotContain("s3cret");
    assertThat(service.encrypt("sso", "s3cret")).isNotEqualTo(stored);
    assertThat(service.decrypt(stored)).isEqualTo("s3cret");
    assertThat(service.hasKey("sso")).isTrue();
  }

  @Test
  @DisplayName("an empty key is left out, and encrypting with it fails")
  void emptyKeyIsUnset() {
    final var service = cipher(Map.of("sso", " "));

    assertThat(service.hasKey("sso")).isFalse();
    assertThatThrownBy(() -> service.encrypt("sso", "x")).isInstanceOf(IllegalStateException.class);
  }

  @Test
  @DisplayName("null and blank decrypt to null")
  void nothingToDecrypt() {
    final var service = cipher(Map.of());

    assertThat(service.decrypt(null)).isNull();
    assertThat(service.decrypt(" ")).isNull();
  }

  @Test
  @DisplayName("an unknown key id, a plain value or a tampered value fails without the value")
  void refusesWhatItCannotRead() {
    final var service = cipher(Map.of("sso", KEY));
    final var stored = service.encrypt("sso", "s3cret");
    final var other = cipher(Map.of("other", KEY)).encrypt("other", "s3cret");
    final var payload = Base64.getDecoder().decode(stored.substring("v1:sso:".length()));
    payload[payload.length - 1] ^= 1;
    final var tampered = "v1:sso:" + Base64.getEncoder().encodeToString(payload);

    assertThatThrownBy(() -> service.decrypt(other))
        .isInstanceOf(SecretCipherException.class)
        .hasMessage("Decryption error");
    assertThatThrownBy(() -> service.decrypt("s3cret")).isInstanceOf(SecretCipherException.class);
    assertThatThrownBy(() -> service.decrypt(tampered)).isInstanceOf(SecretCipherException.class);
    assertThatThrownBy(() -> service.decrypt("v1:sso:AAAA"))
        .isInstanceOf(SecretCipherException.class);
    assertThatThrownBy(() -> service.decrypt("v1:sso:%%%"))
        .isInstanceOf(SecretCipherException.class);
  }

  @Test
  @DisplayName("two key ids derive two keys from the same secret")
  void keyIdsDoNotShareAKey() {
    final var service = cipher(Map.of("a", KEY, "b", KEY));
    final var stored = service.encrypt("a", "x");
    final var underB = "v1:b:" + stored.substring("v1:a:".length());

    assertThatThrownBy(() -> service.decrypt(underB)).isInstanceOf(SecretCipherException.class);
  }

  @Test
  @DisplayName("a bad key id, a key that is not base64 or shorter than 16 bytes stops startup")
  void refusesBadKeys() {
    final var shortKey = Base64.getEncoder().encodeToString(new byte[15]);
    final Map<String, String> badId = Map.of("bad id", KEY);
    final Map<String, String> notBase64 = Map.of("sso", "not base64!");
    final Map<String, String> tooShort = Map.of("sso", shortKey);

    assertThatThrownBy(() -> cipher(badId)).isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> cipher(notBase64)).hasMessageContaining("not valid base64");
    assertThatThrownBy(() -> cipher(tooShort)).hasMessageContaining("at least 16 bytes");
  }

  @Test
  @DisplayName("the key derivation is HKDF-SHA256, 32 bytes, as in Repsy Cloud")
  void derivesThirtyTwoBytes() {
    final var salt = "salt".getBytes(StandardCharsets.UTF_8);
    final var other =
        SecretCipherService.hkdfSha256(
            new byte[16], salt, "repsy/x".getBytes(StandardCharsets.UTF_8));

    assertThat(
            SecretCipherService.hkdfSha256(
                new byte[16], salt, "repsy/sso".getBytes(StandardCharsets.UTF_8)))
        .hasSize(32)
        .isNotEqualTo(other);
  }
}
