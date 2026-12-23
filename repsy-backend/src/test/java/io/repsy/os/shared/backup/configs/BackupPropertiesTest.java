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
package io.repsy.os.shared.backup.configs;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("Database backup settings (RPS-2971)")
class BackupPropertiesTest {

  static BackupProperties properties(
      final @Nullable Boolean enabled,
      final @Nullable String restore,
      final @Nullable String bucket) {
    return new BackupProperties(
        enabled,
        "0 30 2 * * *",
        7,
        Duration.ofMinutes(15),
        restore,
        null,
        new BackupProperties.S3(null, null, bucket, "backups/", null, null, false),
        new BackupProperties.Postgres("pg_dump", "pg_restore", Duration.ofHours(2)));
  }

  @Test
  @DisplayName("is on by default with the repsy-cloud storage only, and as set otherwise")
  void enabledByBackend() {
    assertThat(properties(null, null, null).isEnabledFor("repsy-cloud")).isTrue();
    assertThat(properties(null, null, null).isEnabledFor("fs")).isFalse();
    assertThat(properties(false, null, null).isEnabledFor("repsy-cloud")).isFalse();
    assertThat(properties(true, null, null).isEnabledFor("fs")).isTrue();
  }

  @Test
  @DisplayName("asks for a restore only with a name")
  void restoreRequested() {
    assertThat(properties(null, null, null).isRestoreRequested()).isFalse();
    assertThat(properties(null, " ", null).isRestoreRequested()).isFalse();
    assertThat(properties(null, BackupProperties.RESTORE_LATEST, null).isRestoreRequested())
        .isTrue();
  }

  @Test
  @DisplayName("uses the S3 store only with a bucket")
  void s3Configured() {
    assertThat(properties(null, null, null).s3().isConfigured()).isFalse();
    assertThat(properties(null, null, "").s3().isConfigured()).isFalse();
    assertThat(properties(null, null, "repsy").s3().isConfigured()).isTrue();
  }
}
