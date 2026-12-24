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

import io.repsy.os.shared.storage.configs.StorageEncryptionConfig;
import java.nio.file.Path;
import java.time.Duration;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * The database backup (RPS-2971), {@code repsy.backup.*}.
 *
 * @param enabled whether the scheduled backup runs ({@code REPSY_BACKUP_ENABLED}); unset, it runs
 *     with the {@code repsy-cloud} storage backend only
 * @param cron when it runs ({@code REPSY_BACKUP_CRON}, a Spring cron expression)
 * @param keep how many backups are kept ({@code REPSY_BACKUP_KEEP}); older ones are deleted
 * @param keyCheckInterval how often the task checks that the newest backup is under the current
 *     master key, and backs up at once when it is not (no backup yet, or a rotated key)
 * @param restore the backup to restore into an empty database before the migrations ({@code
 *     REPSY_BACKUP_RESTORE}): {@code latest} or the name of a backup; empty for none
 * @param directory where the file system store keeps the backups ({@code REPSY_BACKUP_DIRECTORY})
 * @param s3 the S3 store, used when its bucket is set
 * @param postgres the PostgreSQL client tools
 */
@ConfigurationProperties(prefix = "repsy.backup")
public record BackupProperties(
    @Nullable Boolean enabled,
    String cron,
    int keep,
    Duration keyCheckInterval,
    @Nullable String restore,
    @Nullable Path directory,
    S3 s3,
    Postgres postgres) {

  /** The value of {@link #restore} that picks the newest backup. */
  public static final String RESTORE_LATEST = "latest";

  /**
   * Whether the scheduled backup runs with the storage backend {@code backend}: as set, or by
   * default with {@code repsy-cloud}, whose installation must survive the loss of its machine.
   */
  public boolean isEnabledFor(final String backend) {
    final var configured = this.enabled;
    return configured == null
        ? StorageEncryptionConfig.EnabledCondition.REPSY_CLOUD_BACKEND.equals(backend)
        : configured;
  }

  /** Whether a restore was asked for. */
  public boolean isRestoreRequested() {
    final var value = this.restore;
    return value != null && !value.isBlank();
  }

  /**
   * An S3 compatible bucket ({@code REPSY_BACKUP_S3_*}). Without access keys the default AWS
   * credentials chain is used.
   */
  public record S3(
      @Nullable String endpoint,
      @Nullable String region,
      @Nullable String bucket,
      String prefix,
      @Nullable String accessKey,
      @Nullable String secretKey,
      boolean pathStyle) {

    /** Whether the S3 store is configured. */
    public boolean isConfigured() {
      return this.bucket != null && !this.bucket.isBlank();
    }
  }

  /**
   * The PostgreSQL client tools, which must be of the server's major version or newer ({@code
   * REPSY_BACKUP_PG_DUMP}, {@code REPSY_BACKUP_PG_RESTORE}).
   */
  public record Postgres(String pgDump, String pgRestore, Duration timeout) {}
}
