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

import io.repsy.core.error_handling.exceptions.ItemAlreadyExistException;
import io.repsy.libs.storage.core.contracts.BackupStore;
import io.repsy.libs.storage.core.dtos.BackupObject;
import io.repsy.os.config.async.MaintenanceTaskExecutorConfig;
import io.repsy.os.generated.model.DatabaseBackupInfo;
import io.repsy.os.generated.model.DatabaseBackupItem;
import io.repsy.os.shared.audit.constants.AuditActions;
import io.repsy.os.shared.audit.constants.AuditDetailKeys;
import io.repsy.os.shared.audit.constants.AuditTargetTypes;
import io.repsy.os.shared.audit.dtos.AuditActor;
import io.repsy.os.shared.audit.dtos.AuditOutcome;
import io.repsy.os.shared.audit.dtos.AuditTarget;
import io.repsy.os.shared.audit.services.AuditEventService;
import io.repsy.os.shared.backup.configs.BackupProperties;
import io.repsy.os.shared.backup.contracts.DatabaseDumper;
import io.repsy.os.shared.backup.dtos.BackupRun;
import io.repsy.os.shared.backup.dtos.StoredBackup;
import io.repsy.os.shared.backup.stores.BackupStoreResolver;
import io.repsy.os.shared.backup.utils.BackupFormatUtils;
import io.repsy.os.shared.backup.utils.BackupWorkDirUtils;
import io.repsy.os.shared.constants.ErrorConstants;
import io.repsy.os.shared.storage.exceptions.StorageEncryptionNotReadyException;
import io.repsy.os.shared.storage.keys.KeyWrapper;
import io.repsy.os.shared.storage.services.StorageMasterKeyService;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.time.Instant;
import java.util.Arrays;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.ReentrantLock;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/**
 * The encrypted database backup (RPS-2971, epic RPS-2948).
 *
 * <p>A backup dumps the database ({@link DatabaseDumper}), encrypts the dump with a key derived
 * from the storage master key ({@link BackupFormatUtils}), stores it in the backup store and then
 * deletes all but the newest {@code REPSY_BACKUP_KEEP} backups. The plaintext dump lives only in an
 * owner-only work directory, which is deleted before the run ends.
 *
 * <p>The backup key is derived from the master key, so the backups need the storage encryption. A
 * rotation of the master key (RPS-2952) leaves the stored backups as they are: each names the key
 * it was made under, the recovery file of that key still opens it, and the task backs up under the
 * new key at once ({@link #isNewestUnderCurrentKey}), so the newest backup always opens with the
 * current recovery file.
 */
@Service
@Slf4j
public class DatabaseBackupService implements SmartInitializingSingleton {

  private final BackupStoreResolver stores;
  private final DatabaseDumper dumper;
  private final StorageMasterKeyService masterKeys;
  private final AuditEventService auditEventService;
  private final BackupProperties properties;
  private final Executor executor;
  private final boolean enabled;
  private final ReentrantLock running = new ReentrantLock();
  private final AtomicReference<@Nullable BackupRun> lastSuccess = new AtomicReference<>();
  private final AtomicReference<@Nullable BackupRun> lastFailure = new AtomicReference<>();
  private final AtomicReference<@Nullable String> newestKeyId = new AtomicReference<>();

  public DatabaseBackupService(
      final BackupStoreResolver stores,
      final DatabaseDumper dumper,
      final StorageMasterKeyService masterKeys,
      final AuditEventService auditEventService,
      final BackupProperties properties,
      @Qualifier(MaintenanceTaskExecutorConfig.BEAN_NAME) final Executor executor,
      @Value("${os.app.storage.backend:file-system}") final String backend) {
    this.stores = stores;
    this.dumper = dumper;
    this.masterKeys = masterKeys;
    this.auditEventService = auditEventService;
    this.properties = properties;
    this.executor = executor;
    this.enabled = properties.isEnabledFor(backend);
  }

  /** Fails the start when the backup is on but cannot run: no encryption, or no store. */
  @Override
  public void afterSingletonsInstantiated() {
    if (!this.enabled) {
      return;
    }

    if (!this.masterKeys.isEnabled()) {
      throw new IllegalStateException(
          "REPSY_BACKUP_ENABLED needs the storage encryption, whose master key encrypts the"
              + " backups: set STORAGE_ENCRYPTION_ENABLED=true, or REPSY_BACKUP_ENABLED=false");
    }

    if (this.properties.keep() < 1) {
      throw new IllegalStateException("REPSY_BACKUP_KEEP must be at least 1");
    }

    log.info(
        "Database backup on: {} ({}), the newest {} kept in {}",
        this.dumper.dialect(),
        this.properties.cron(),
        this.properties.keep(),
        this.describeStore());
  }

  /**
   * Where the backups go. A store that is missing fails the start when the backup was turned on
   * explicitly; when it is only on by default ({@code repsy-cloud} with a storage plugin that has
   * no store yet), the start goes on and every run fails with the reason, in the log and the panel.
   */
  private String describeStore() {
    try {
      return this.stores.resolve().describe();
    } catch (final IllegalStateException e) {
      if (this.properties.enabled() != null) {
        throw e;
      }

      log.error("Database backup cannot run: {}", e.getMessage());
      return "nowhere";
    }
  }

  public boolean isEnabled() {
    return this.enabled;
  }

  /**
   * Takes a backup now, on the calling thread.
   *
   * @throws ItemAlreadyExistException {@code databaseBackupRunning} when a backup is running
   * @throws StorageEncryptionNotReadyException while the master key is not set up
   * @throws UncheckedIOException when the backup fails
   */
  public StoredBackup backUp() {
    if (!this.running.tryLock()) {
      throw new ItemAlreadyExistException(ErrorConstants.DATABASE_BACKUP_RUNNING);
    }

    try {
      return this.backUpLocked();
    } finally {
      this.running.unlock();
    }
  }

  /**
   * Starts a backup on the maintenance executor, for an ADMIN in the panel.
   *
   * @throws ItemAlreadyExistException {@code databaseBackupDisabled} when the backup is off, {@code
   *     databaseBackupRunning} when one is running
   */
  public void startBackup() {
    if (!this.enabled) {
      throw new ItemAlreadyExistException(ErrorConstants.DATABASE_BACKUP_DISABLED);
    }

    if (this.running.isLocked()) {
      throw new ItemAlreadyExistException(ErrorConstants.DATABASE_BACKUP_RUNNING);
    }

    this.auditEventService.record(
        AuditActions.DATABASE_BACKUP_START,
        AuditTarget.of(AuditTargetTypes.DATABASE_BACKUP, this.dumper.dialect()));
    this.executor.execute(this::backUpQuietly);
  }

  /** Takes a backup and logs a failure instead of throwing it, for the background runs. */
  public void backUpQuietly() {
    try {
      this.backUp();
    } catch (final StorageEncryptionNotReadyException _) {
      log.info("Database backup skipped: the storage master key is not set up yet");
    } catch (final RuntimeException e) {
      log.warn("Database backup failed: {}", e.getMessage(), e);
    }
  }

  /**
   * Whether the newest backup is under the master key in use. False with no backup yet, or after a
   * rotation: then the task backs up at once. Lists the store only until it knows.
   */
  public boolean isNewestUnderCurrentKey() {
    final var current = this.masterKeys.withWrapper(KeyWrapper::keyId);
    final var known = this.newestKeyId.get();

    if (known != null) {
      return known.equals(current);
    }

    final var newest = this.list().stream().findFirst();
    newest.ifPresent(backup -> this.newestKeyId.set(backup.keyId()));
    return newest.map(backup -> backup.keyId().equals(current)).orElse(false);
  }

  /**
   * The backups in the store, newest first.
   *
   * @throws UncheckedIOException when the store cannot be listed
   */
  public List<StoredBackup> list() {
    try {
      return parse(this.stores.resolve().list());
    } catch (final IOException e) {
      throw new UncheckedIOException("The backup store cannot be listed: " + e.getMessage(), e);
    }
  }

  /** The state of the backup and the stored backups, for the panel. */
  public DatabaseBackupInfo getInfo() {
    final var info =
        new DatabaseBackupInfo()
            .enabled(this.enabled)
            .running(this.running.isLocked())
            .dialect(this.dumper.dialect())
            .schedule(this.properties.cron())
            .keep(this.properties.keep());
    Optional.ofNullable(this.lastSuccess.get()).ifPresent(run -> info.lastSuccessAt(run.at()));
    Optional.ofNullable(this.lastFailure.get())
        .ifPresent(run -> info.lastFailureAt(run.at()).lastError(run.error()));

    if (this.enabled) {
      this.addStore(info);
    }

    return info;
  }

  private void addStore(final DatabaseBackupInfo info) {
    try {
      final var current = this.currentKeyId();
      info.store(this.stores.resolve().describe())
          .backups(this.list().stream().map(backup -> toItem(backup, current)).toList());
    } catch (final IllegalStateException | UncheckedIOException e) {
      info.lastError(e.getMessage());
    }
  }

  /** The backups of an object listing, newest first; objects that are no backup are left out. */
  static List<StoredBackup> parse(final Collection<BackupObject> objects) {
    return objects.stream()
        .map(object -> BackupFormatUtils.parseName(object.name(), object.size()))
        .flatMap(Optional::stream)
        .sorted(Comparator.comparing(StoredBackup::createdAt).reversed())
        .toList();
  }

  private StoredBackup backUpLocked() {
    final var key =
        this.masterKeys.withWrapper(
            wrapper ->
                new DerivedKey(wrapper.keyId(), wrapper.deriveKey(BackupFormatUtils.KEY_PURPOSE)));
    final var name =
        BackupFormatUtils.objectName(Instant.now(), key.keyId(), this.dumper.dialect());

    try {
      final var backup = this.store(name, key);
      this.lastSuccess.set(new BackupRun(Instant.now(), name, null));
      this.newestKeyId.set(backup.keyId());
      this.auditEventService.record(
          AuditActions.DATABASE_BACKUP_CREATE,
          AuditTarget.of(AuditTargetTypes.DATABASE_BACKUP, name));
      log.info("Database backup {} stored ({} bytes)", name, backup.size());
      this.prune();
      return backup;
    } catch (final IOException e) {
      this.fail(name, e);
      throw new UncheckedIOException("The database backup failed: " + e.getMessage(), e);
    } finally {
      Arrays.fill(key.bytes(), (byte) 0);
    }
  }

  private StoredBackup store(final String name, final DerivedKey key) throws IOException {
    final var workDir = BackupWorkDirUtils.create();

    try {
      final var plain = workDir.resolve("dump");
      final var encrypted = workDir.resolve(name);
      this.dumper.dump(plain);
      BackupFormatUtils.encrypt(plain, encrypted, key.bytes(), key.keyId(), this.dumper.dialect());
      Files.delete(plain);

      this.resolveStore().write(name, encrypted);
      return BackupFormatUtils.parseName(name, Files.size(encrypted)).orElseThrow();
    } finally {
      BackupWorkDirUtils.delete(workDir);
    }
  }

  private BackupStore resolveStore() throws IOException {
    try {
      return this.stores.resolve();
    } catch (final IllegalStateException e) {
      throw new IOException(e.getMessage(), e);
    }
  }

  private void fail(final String name, final IOException e) {
    final var reason = String.valueOf(e.getMessage());
    this.lastFailure.set(new BackupRun(Instant.now(), null, reason));
    this.auditEventService.recordFailure(
        AuditActor.system(),
        AuditActions.DATABASE_BACKUP_CREATE,
        AuditTarget.of(AuditTargetTypes.DATABASE_BACKUP, name),
        AuditOutcome.FAILED,
        Map.of(AuditDetailKeys.REASON, reason));
  }

  /** Deletes all but the newest {@code keep} backups; a failure waits for the next run. */
  private void prune() {
    try {
      final var store = this.stores.resolve();
      this.list().stream().skip(this.properties.keep()).forEach(old -> deleteQuietly(store, old));
    } catch (final UncheckedIOException e) {
      log.warn("Old database backups not deleted: {}", e.getMessage());
    }
  }

  private static void deleteQuietly(final BackupStore store, final StoredBackup backup) {
    try {
      store.delete(backup.name());
      log.info("Database backup {} deleted (past the number to keep)", backup.name());
    } catch (final IOException e) {
      log.warn("Database backup {} not deleted: {}", backup.name(), e.getMessage());
    }
  }

  private @Nullable String currentKeyId() {
    try {
      return this.masterKeys.withWrapper(KeyWrapper::keyId);
    } catch (final StorageEncryptionNotReadyException _) {
      return null;
    }
  }

  private static DatabaseBackupItem toItem(
      final StoredBackup backup, final @Nullable String currentKeyId) {
    return new DatabaseBackupItem()
        .name(backup.name())
        .createdAt(backup.createdAt())
        .keyId(backup.keyId())
        .size(backup.size())
        .currentKey(backup.keyId().equals(currentKeyId));
  }

  /**
   * The backup key and the id of the master key it was derived from. Equality compares the key
   * bytes, and {@link #toString()} leaves them out.
   */
  private record DerivedKey(String keyId, byte[] bytes) {

    @Override
    public boolean equals(final @Nullable Object other) {
      return other instanceof DerivedKey(final String otherKeyId, final byte[] otherBytes)
          && this.keyId.equals(otherKeyId)
          && Arrays.equals(this.bytes, otherBytes);
    }

    @Override
    public int hashCode() {
      return Objects.hash(this.keyId, Arrays.hashCode(this.bytes));
    }

    @Override
    public String toString() {
      return "DerivedKey[keyId=" + this.keyId + "]";
    }
  }
}
