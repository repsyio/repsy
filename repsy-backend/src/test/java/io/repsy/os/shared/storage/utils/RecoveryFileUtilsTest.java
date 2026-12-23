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
package io.repsy.os.shared.storage.utils;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.util.Arrays;
import java.util.Base64;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("Recovery file of the storage master key")
class RecoveryFileUtilsTest {

  private static final byte[] KEY = new byte[32];
  private static final byte[] OTHER = new byte[32];

  static {
    Arrays.fill(KEY, (byte) 7);
    Arrays.fill(OTHER, (byte) 9);
  }

  @Test
  @DisplayName("a recovery file reads back the key it was written with")
  void roundTrips() {
    final var file = RecoveryFileUtils.format(KEY, Instant.parse("2026-12-23T10:00:00Z"));

    assertThat(file)
        .contains("key-id: " + RecoveryFileUtils.keyIdOf(KEY))
        .contains("checksum: " + RecoveryFileUtils.checksumOf(KEY))
        .contains("created-at: 2026-12-23T10:00:00Z");
    assertThat(RecoveryFileUtils.parse(file)).isEqualTo(KEY);
  }

  @Test
  @DisplayName("the key id and checksum are stable, short and differ between keys")
  void idsAreStable() {
    assertThat(RecoveryFileUtils.keyIdOf(KEY))
        .isEqualTo(RecoveryFileUtils.keyIdOf(KEY.clone()))
        .matches("mk-[0-9a-f]{16}")
        .isNotEqualTo(RecoveryFileUtils.keyIdOf(OTHER));
    assertThat(RecoveryFileUtils.checksumOf(KEY))
        .matches("[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}")
        .isNotEqualTo(RecoveryFileUtils.checksumOf(OTHER));
  }

  @Test
  @DisplayName("a file that holds only the base64 of a key is read")
  void readsAPlainKey() {
    assertThat(RecoveryFileUtils.parse("\n" + Base64.getEncoder().encodeToString(KEY) + "\n"))
        .isEqualTo(KEY);
  }

  @Test
  @DisplayName("a checksum is compared without case, spaces or dashes")
  void normalizesChecksums() {
    assertThat(RecoveryFileUtils.normalizeChecksum(" AB12-cd34 ef56 ")).isEqualTo("ab12cd34ef56");
  }

  @Test
  @DisplayName("a changed key, a wrong key id, no key or a short key is refused")
  void refusesBadFiles() {
    final var file = RecoveryFileUtils.format(KEY, Instant.EPOCH);
    final var changedKey =
        file.replace(
            Base64.getEncoder().encodeToString(KEY), Base64.getEncoder().encodeToString(OTHER));
    final var otherChecksum = RecoveryFileUtils.checksumOf(OTHER);
    final var changedChecksum = file.replace(RecoveryFileUtils.checksumOf(KEY), otherChecksum);
    final var shortKey = Base64.getEncoder().encodeToString(new byte[8]);

    assertThatThrownBy(() -> RecoveryFileUtils.parse(changedKey))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("key id");
    assertThatThrownBy(() -> RecoveryFileUtils.parse(changedChecksum))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("checksum");
    assertThatThrownBy(() -> RecoveryFileUtils.parse("# nothing\nkey-id: mk-1\n"))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("no master-key");
    assertThatThrownBy(() -> RecoveryFileUtils.parse(shortKey))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("at least");
    assertThatThrownBy(() -> RecoveryFileUtils.decodeKey("not base64!"))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("base64");
  }
}
