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
package io.repsy.os.shared.backup.stores;

import io.repsy.libs.storage.core.contracts.BackupStore;
import io.repsy.os.shared.backup.configs.BackupProperties;
import io.repsy.os.shared.storage.configs.StorageEncryptionConfig;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicReference;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Picks the store of the database backups (RPS-2971), on first use:
 *
 * <ol>
 *   <li>the {@link BackupStore} bean of a storage plugin: the {@code repsy-cloud} backend keeps the
 *       backups in the prefix of the account in Repsy Cloud;
 *   <li>the S3 bucket of {@code REPSY_BACKUP_S3_BUCKET};
 *   <li>the directory of {@code REPSY_BACKUP_DIRECTORY}, except with the {@code repsy-cloud}
 *       backend, where a backup on the same machine is no backup.
 * </ol>
 *
 * The store is not a bean of its own, so a plugin's bean never meets a second one.
 */
@Component
@Slf4j
public class BackupStoreResolver implements DisposableBean {

  private final ObjectProvider<BackupStore> contributed;
  private final BackupProperties properties;
  private final String backend;
  private final AtomicReference<@Nullable BackupStore> resolved = new AtomicReference<>();

  public BackupStoreResolver(
      final ObjectProvider<BackupStore> contributed,
      final BackupProperties properties,
      @Value("${os.app.storage.backend:file-system}") final String backend) {
    this.contributed = contributed;
    this.properties = properties;
    this.backend = backend;
  }

  /**
   * The store.
   *
   * @throws IllegalStateException when no store is configured
   */
  public BackupStore resolve() {
    final var current = this.resolved.get();

    if (current != null) {
      return current;
    }

    final var built = this.build();

    if (!this.resolved.compareAndSet(null, built)) {
      closeIfOwned(built);
      return Objects.requireNonNull(this.resolved.get());
    }

    log.info("Database backups are kept in {}", built.describe());
    return built;
  }

  @Override
  public void destroy() {
    final var current = this.resolved.getAndSet(null);

    if (current != null) {
      closeIfOwned(current);
    }
  }

  private BackupStore build() {
    final var plugin = this.contributed.getIfUnique();

    if (plugin != null) {
      return plugin;
    }

    if (this.properties.s3().isConfigured()) {
      return S3BackupStore.of(this.properties.s3());
    }

    if (StorageEncryptionConfig.EnabledCondition.REPSY_CLOUD_BACKEND.equals(this.backend)) {
      throw new IllegalStateException(
          "The repsy-cloud storage backend provides no database backup store: update the"
              + " storage plugin, set REPSY_BACKUP_S3_BUCKET, or set REPSY_BACKUP_ENABLED=false");
    }

    final var directory = this.properties.directory();

    if (directory == null) {
      throw new IllegalStateException(
          "No database backup store: set REPSY_BACKUP_DIRECTORY or REPSY_BACKUP_S3_BUCKET");
    }

    return new FileSystemBackupStore(directory);
  }

  private static void closeIfOwned(final BackupStore store) {
    if (store instanceof final S3BackupStore s3) {
      s3.close();
    }
  }
}
