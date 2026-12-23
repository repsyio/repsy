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
package io.repsy.os.shared.storage.keys;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.repsy.os.shared.crypto.CryptoProperties;
import io.repsy.os.shared.crypto.SecretCipherException;
import io.repsy.os.shared.crypto.SecretCipherService;
import io.repsy.os.shared.storage.utils.RecoveryFileUtils;
import java.util.Arrays;
import java.util.Base64;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("Local key wrapper")
class LocalKeyWrapperTest {

  private static final byte[] MASTER = filled(3);
  private static final byte[] DATA_KEY = filled(5);

  private static byte[] filled(final int value) {
    final var bytes = new byte[32];
    Arrays.fill(bytes, (byte) value);
    return bytes;
  }

  @Test
  @DisplayName("wraps and unwraps a data key, and names the master key by its id")
  void wrapsAndUnwraps() {
    final var wrapper = new LocalKeyWrapper(MASTER);
    final var wrapped = wrapper.wrap(DATA_KEY);

    assertThat(wrapped).startsWith("v1:storage:").hasSizeLessThanOrEqualTo(255);
    assertThat(wrapper.unwrap(wrapped)).isEqualTo(DATA_KEY);
    assertThat(wrapper.keyId()).isEqualTo(RecoveryFileUtils.keyIdOf(MASTER));
    assertThat(wrapper.toString()).doesNotContain(Base64.getEncoder().encodeToString(MASTER));
  }

  @Test
  @DisplayName("unwraps the data keys RPS-2950 wrapped with the storage key of SecretCipherService")
  void readsTheKeysOfRps2950() {
    final var cipher =
        new SecretCipherService(
            new CryptoProperties(Map.of("storage", Base64.getEncoder().encodeToString(MASTER))));
    final var wrapped =
        cipher.encrypt(
            SecretCipherService.STORAGE_KEY_ID, Base64.getEncoder().encodeToString(DATA_KEY));

    assertThat(new LocalKeyWrapper(MASTER).unwrap(wrapped)).isEqualTo(DATA_KEY);
  }

  @Test
  @DisplayName("another master key does not unwrap")
  void otherKeyFails() {
    final var wrapped = new LocalKeyWrapper(MASTER).wrap(DATA_KEY);
    final var other = new LocalKeyWrapper(filled(4));

    assertThatThrownBy(() -> other.unwrap(wrapped)).isInstanceOf(SecretCipherException.class);
  }

  @Test
  @DisplayName("derives the same key for a purpose, another for another purpose or master key")
  void derivesKeysPerPurposeAndMasterKey() {
    final var wrapper = new LocalKeyWrapper(MASTER);
    final var backupKey = wrapper.deriveKey("repsy/database-backup/v1");

    assertThat(backupKey).hasSize(32).isEqualTo(wrapper.deriveKey("repsy/database-backup/v1"));
    assertThat(backupKey)
        .isNotEqualTo(MASTER)
        .isNotEqualTo(wrapper.deriveKey("repsy/other/v1"))
        .isNotEqualTo(new LocalKeyWrapper(filled(4)).deriveKey("repsy/database-backup/v1"));
  }
}
