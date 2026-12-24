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
package io.repsy.os.shared.backup.services;

import io.repsy.libs.storage.core.contracts.BackupStore;
import io.repsy.os.shared.backup.configs.BackupProperties;
import io.repsy.os.shared.backup.contracts.DatabaseDumper;
import io.repsy.os.shared.backup.dtos.StoredBackup;
import io.repsy.os.shared.backup.stores.BackupStoreResolver;
import io.repsy.os.shared.backup.utils.BackupFormatUtils;
import io.repsy.os.shared.backup.utils.BackupWorkDirUtils;
import io.repsy.os.shared.crypto.CryptoProperties;
import io.repsy.os.shared.crypto.SecretCipherService;
import io.repsy.os.shared.storage.configs.StorageEncryptionProperties;
import io.repsy.os.shared.storage.keys.LocalKeyWrapper;
import io.repsy.os.shared.storage.services.StorageMasterKeyService;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import lombok.extern.slf4j.Slf4j;
import org.flywaydb.core.Flyway;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;

/**
 * Restores a database backup into an empty installation (RPS-2971), before the migrations run.
 *
 * <p>Asked for with {@code REPSY_BACKUP_RESTORE} ({@code latest}, or the name of a backup), with
 * the master key of the installation that took it: {@code STORAGE_ENCRYPT_KEY}, or its recovery
 * file copied to {@code STORAGE_ENCRYPT_KEY_FILE}. The database must be empty: a restore never
 * overwrites one. {@code latest} picks the newest backup of this database that the given master key
 * opens; a backup made under a key that was rotated since needs the recovery file of that key. The
 * migrations newer than the backup run right after it, so a backup of an older release restores
 * into a newer one.
 */
@Service
@Slf4j
public class DatabaseRestoreService {

  private final BackupProperties properties;
  private final BackupStoreResolver stores;
  private final DatabaseDumper dumper;
  private final @Nullable String environmentKey;
  private final StorageEncryptionProperties encryption;
  private final AtomicReference<@Nullable StoredBackup> restored = new AtomicReference<>();

  public DatabaseRestoreService(
      final BackupProperties properties,
      final BackupStoreResolver stores,
      final DatabaseDumper dumper,
      final CryptoProperties cryptoProperties,
      final StorageEncryptionProperties encryption) {
    this.properties = properties;
    this.stores = stores;
    this.dumper = dumper;
    this.environmentKey = cryptoProperties.keys().get(SecretCipherService.STORAGE_KEY_ID);
    this.encryption = encryption;
  }

  /**
   * Restores the backup {@code REPSY_BACKUP_RESTORE} names into the empty database of {@code
   * flyway}, when one is named.
   *
   * @throws IllegalStateException when the database is not empty, the master key is missing, or no
   *     backup can be restored: the start fails then
   */
  public void restoreIfRequested(final Flyway flyway) {
    if (!this.properties.isRestoreRequested()) {
      return;
    }

    if (flyway.info().applied().length > 0) {
      throw new IllegalStateException(
          "REPSY_BACKUP_RESTORE is set, but the database is not empty: a backup is restored into"
              + " an empty database only. Start without REPSY_BACKUP_RESTORE to keep this one.");
    }

    final var masterKey =
        StorageMasterKeyService.loadKey(this.environmentKey, this.encryption.keyFile())
            .orElseThrow(
                () ->
                    new IllegalStateException(
                        "A restore needs the master key of the installation: set"
                            + " STORAGE_ENCRYPT_KEY to the master-key of its recovery file, or"
                            + " copy the recovery file to STORAGE_ENCRYPT_KEY_FILE"));
    final var wrapper = new LocalKeyWrapper(masterKey);
    final var backup = this.pick(wrapper.keyId());
    final var backupKey = wrapper.deriveKey(BackupFormatUtils.KEY_PURPOSE);

    try {
      this.restore(this.stores.resolve(), backup, backupKey);
    } catch (final IOException e) {
      throw new IllegalStateException(
          "The backup %s cannot be restored: %s".formatted(backup.name(), e.getMessage()), e);
    } finally {
      Arrays.fill(backupKey, (byte) 0);
      Arrays.fill(masterKey, (byte) 0);
    }

    this.restored.set(backup);
    log.info(
        "Restored the database backup {} of {} (master key {})",
        backup.name(),
        backup.createdAt(),
        backup.keyId());
  }

  /** The backup this start restored, if it restored one. */
  public Optional<StoredBackup> restoredBackup() {
    return Optional.ofNullable(this.restored.get());
  }

  private StoredBackup pick(final String keyId) {
    final List<StoredBackup> backups;

    try {
      backups = DatabaseBackupService.parse(this.stores.resolve().list());
    } catch (final IOException e) {
      throw new UncheckedIOException("The backup store cannot be listed", e);
    }

    final var ofDialect =
        backups.stream()
            .filter(backup -> backup.dialect().equals(this.dumper.dialect()))
            .filter(this::isRequested)
            .sorted(Comparator.comparing(StoredBackup::createdAt).reversed())
            .toList();
    final var match = ofDialect.stream().filter(b -> b.keyId().equals(keyId)).findFirst();

    if (match.isEmpty()) {
      throw new IllegalStateException(
          "No %s backup in %s opens with master key %s (found %d %s backups%s)"
              .formatted(
                  this.dumper.dialect(),
                  this.stores.resolve().describe(),
                  keyId,
                  ofDialect.size(),
                  this.dumper.dialect(),
                  ofDialect.isEmpty()
                      ? ""
                      : ", the newest of master key " + ofDialect.getFirst().keyId()));
    }

    if (!ofDialect.getFirst().keyId().equals(keyId)) {
      log.warn(
          "The newest backup {} was made under master key {}; restoring the older {}, the newest"
              + " that master key {} opens",
          ofDialect.getFirst().name(),
          ofDialect.getFirst().keyId(),
          match.get().name(),
          keyId);
    }

    return match.get();
  }

  private boolean isRequested(final StoredBackup backup) {
    final var requested = String.valueOf(this.properties.restore()).strip();
    return BackupProperties.RESTORE_LATEST.equals(requested) || backup.name().equals(requested);
  }

  private void restore(final BackupStore store, final StoredBackup backup, final byte[] backupKey)
      throws IOException {
    final var workDir = BackupWorkDirUtils.create();

    try {
      final var plain = workDir.resolve("dump");

      try (var in = store.read(backup.name())) {
        final var header = BackupFormatUtils.readHeader(in);

        if (!header.keyId().equals(backup.keyId()) || !header.dialect().equals(backup.dialect())) {
          throw new IOException("The header of the backup does not match its name");
        }

        BackupFormatUtils.decrypt(in, header, backupKey, plain);
      }

      this.dumper.restore(plain);
    } finally {
      BackupWorkDirUtils.delete(workDir);
    }
  }
}
