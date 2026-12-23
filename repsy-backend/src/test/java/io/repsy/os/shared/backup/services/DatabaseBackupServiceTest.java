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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.repsy.core.error_handling.exceptions.ItemAlreadyExistException;
import io.repsy.os.shared.audit.constants.AuditActions;
import io.repsy.os.shared.audit.dtos.AuditOutcome;
import io.repsy.os.shared.audit.services.AuditEventService;
import io.repsy.os.shared.backup.configs.BackupProperties;
import io.repsy.os.shared.backup.contracts.DatabaseDumper;
import io.repsy.os.shared.backup.dtos.StoredBackup;
import io.repsy.os.shared.backup.stores.BackupStoreResolver;
import io.repsy.os.shared.backup.utils.BackupFormatUtils;
import io.repsy.os.shared.crypto.CryptoProperties;
import io.repsy.os.shared.crypto.SecretCipherService;
import io.repsy.os.shared.storage.configs.StorageEncryptionProperties;
import io.repsy.os.shared.storage.exceptions.StorageEncryptionNotReadyException;
import io.repsy.os.shared.storage.keys.KeyWrapper;
import io.repsy.os.shared.storage.keys.LocalKeyWrapper;
import io.repsy.os.shared.storage.services.StorageMasterKeyService;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationInfo;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.ObjectProvider;

@DisplayName("Database backup and restore services (RPS-2971)")
class DatabaseBackupServiceTest {

  private static final String DUMP = "CREATE TABLE repo (name varchar(64)); -- backup-releases";
  private static final String FS = "file-system";
  private static final String CLOUD = "repsy-cloud";

  @TempDir private Path dir;

  private final FakeDumper dumper = new FakeDumper();
  private final StorageMasterKeyService masterKeys = mock(StorageMasterKeyService.class);
  private final AuditEventService audit = mock(AuditEventService.class);
  private final AtomicReference<KeyWrapper> wrapper = new AtomicReference<>();

  private static byte[] key(final int value) {
    final var bytes = new byte[32];
    Arrays.fill(bytes, (byte) value);
    return bytes;
  }

  @BeforeEach
  @SuppressWarnings("unchecked")
  void setUp() {
    this.useMasterKey(key(1));
    when(this.masterKeys.isEnabled()).thenReturn(true);
    when(this.masterKeys.withWrapper(any()))
        .thenAnswer(
            invocation -> {
              final var current = this.wrapper.get();
              if (current == null) {
                throw new StorageEncryptionNotReadyException();
              }
              return invocation.<Function<KeyWrapper, Object>>getArgument(0).apply(current);
            });
  }

  private void useMasterKey(final byte @Nullable [] bytes) {
    this.wrapper.set(bytes == null ? null : new LocalKeyWrapper(bytes));
  }

  private BackupProperties properties(
      final @Nullable Boolean enabled, final int keep, final @Nullable String restore) {
    return new BackupProperties(
        enabled,
        "0 30 2 * * *",
        keep,
        Duration.ofMinutes(15),
        restore,
        this.dir.resolve("backups"),
        new BackupProperties.S3(null, null, null, "backups/", null, null, false),
        new BackupProperties.Postgres("pg_dump", "pg_restore", Duration.ofHours(2)));
  }

  @SuppressWarnings("unchecked")
  private BackupStoreResolver resolver(final BackupProperties properties, final String backend) {
    return new BackupStoreResolver(mock(ObjectProvider.class), properties, backend);
  }

  private DatabaseBackupService service(final BackupProperties properties, final String backend) {
    return new DatabaseBackupService(
        this.resolver(properties, backend),
        this.dumper,
        this.masterKeys,
        this.audit,
        properties,
        Runnable::run,
        backend);
  }

  private DatabaseBackupService service() {
    return this.service(this.properties(true, 2, null), FS);
  }

  private DatabaseRestoreService restoreService(final String restore, final byte[] key) {
    final var properties = this.properties(true, 2, restore);
    return new DatabaseRestoreService(
        properties,
        this.resolver(properties, FS),
        this.dumper,
        new CryptoProperties(
            Map.of(SecretCipherService.STORAGE_KEY_ID, Base64.getEncoder().encodeToString(key))),
        new StorageEncryptionProperties(true, null));
  }

  private static Flyway emptyDatabase() {
    final var flyway = mock(Flyway.class, RETURNS_DEEP_STUBS);
    when(flyway.info().applied()).thenReturn(new MigrationInfo[0]);
    return flyway;
  }

  @Test
  @DisplayName("stores an encrypted backup, records it and keeps only the newest ones")
  void backsUpAndPrunes() throws IOException {
    final var service = this.service();
    final var backups = Files.createDirectories(this.dir.resolve("backups"));
    final var keyId = new LocalKeyWrapper(key(1)).keyId();
    for (final var day : List.of("2026-01-01", "2026-01-02")) {
      Files.writeString(
          backups.resolve(
              BackupFormatUtils.objectName(Instant.parse(day + "T00:00:00Z"), keyId, "h2")),
          "old");
    }
    Files.writeString(backups.resolve("notes.txt"), "not a backup");

    final var backup = service.backUp();

    assertThat(backup.keyId()).isEqualTo(keyId);
    assertThat(service.list())
        .extracting(StoredBackup::name)
        .hasSize(2)
        .first()
        .isEqualTo(backup.name());
    assertThat(Files.readString(backups.resolve(backup.name()), StandardCharsets.ISO_8859_1))
        .startsWith("RPSYDBK1")
        .doesNotContain("backup-releases");
    assertThat(backups.resolve("notes.txt")).exists();
    verify(this.audit).record(eq(AuditActions.DATABASE_BACKUP_CREATE), any());

    final var info = service.getInfo();
    assertThat(info.getEnabled()).isTrue();
    assertThat(info.getRunning()).isFalse();
    assertThat(info.getLastSuccessAt()).isNotNull();
    assertThat(info.getStore()).contains("backups");
    assertThat(info.getBackups())
        .isNotEmpty()
        .allMatch(item -> Boolean.TRUE.equals(item.getCurrentKey()));
  }

  @Test
  @DisplayName("restores the newest backup the master key opens into the empty database")
  void restores() {
    final var service = this.service();
    service.backUp();
    this.useMasterKey(key(2));
    final var newer = service.backUp();

    final var restore = this.restoreService(BackupProperties.RESTORE_LATEST, key(2));
    restore.restoreIfRequested(emptyDatabase());

    assertThat(restore.restoredBackup()).contains(newer);
    assertThat(this.dumper.restored).containsExactly(DUMP);

    final var older = this.restoreService(BackupProperties.RESTORE_LATEST, key(1));
    older.restoreIfRequested(emptyDatabase());
    assertThat(older.restoredBackup()).get().isNotEqualTo(newer);
  }

  @Test
  @DisplayName("refuses a restore it cannot do, and does nothing unasked")
  void refusesRestore() {
    this.service().backUp();

    final var unasked = this.restoreService(" ", key(1));
    final var flyway = mock(Flyway.class);
    unasked.restoreIfRequested(flyway);
    assertThat(unasked.restoredBackup()).isEmpty();

    final var notEmpty = mock(Flyway.class, RETURNS_DEEP_STUBS);
    when(notEmpty.info().applied()).thenReturn(new MigrationInfo[] {mock(MigrationInfo.class)});
    final var intoUsedDatabase = this.restoreService("latest", key(1));
    assertThatThrownBy(() -> intoUsedDatabase.restoreIfRequested(notEmpty))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("not empty");

    final var empty = emptyDatabase();
    final var withOtherKey = this.restoreService("latest", key(3));
    assertThatThrownBy(() -> withOtherKey.restoreIfRequested(empty))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("opens with master key");

    final var ofMissingName = this.restoreService("repsy-db-other.h2.rbk", key(1));
    assertThatThrownBy(() -> ofMissingName.restoreIfRequested(empty))
        .isInstanceOf(IllegalStateException.class);

    final var properties = this.properties(true, 2, "latest");
    final var noKey =
        new DatabaseRestoreService(
            properties,
            this.resolver(properties, FS),
            this.dumper,
            new CryptoProperties(Map.of()),
            new StorageEncryptionProperties(true, null));
    assertThatThrownBy(() -> noKey.restoreIfRequested(empty))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("master key");
  }

  @Test
  @DisplayName("fails a restore whose backup does not decrypt")
  void damagedBackup() throws IOException {
    final var backup = this.service().backUp();
    final var file = this.dir.resolve("backups").resolve(backup.name());
    final var bytes = Files.readAllBytes(file);
    bytes[bytes.length - 1] ^= 1;
    Files.write(file, bytes);

    final var restore = this.restoreService("latest", key(1));
    final var empty = emptyDatabase();
    assertThatThrownBy(() -> restore.restoreIfRequested(empty))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("cannot be restored");
    assertThat(this.dumper.restored).isEmpty();
  }

  @Test
  @DisplayName("knows whether the newest backup is under the master key in use")
  void newestUnderCurrentKey() {
    final var service = this.service();
    assertThat(service.isNewestUnderCurrentKey()).isFalse();

    service.backUp();
    assertThat(service.isNewestUnderCurrentKey()).isTrue();
    assertThat(this.service().isNewestUnderCurrentKey()).isTrue();

    this.useMasterKey(key(2));
    assertThat(service.isNewestUnderCurrentKey()).isFalse();
    assertThat(service.getInfo().getBackups())
        .isNotEmpty()
        .noneMatch(item -> Boolean.TRUE.equals(item.getCurrentKey()));
  }

  @Test
  @DisplayName("records a failed backup and shows its reason")
  void recordsFailure() {
    final var service = this.service();
    this.dumper.failure = "pg_dump: connection refused";

    assertThatThrownBy(service::backUp)
        .isInstanceOf(UncheckedIOException.class)
        .hasMessageContaining("connection refused");
    assertThatCode(service::backUpQuietly).doesNotThrowAnyException();

    verify(this.audit, times(2))
        .recordFailure(
            any(),
            eq(AuditActions.DATABASE_BACKUP_CREATE),
            any(),
            eq(AuditOutcome.FAILED),
            anyMap());
    assertThat(service.getInfo().getLastError()).contains("connection refused");
    assertThat(service.getInfo().getLastFailureAt()).isNotNull();
  }

  @Test
  @DisplayName("skips a background backup while the master key is not set up")
  void skipsWithoutMasterKey() {
    final var service = this.service();
    this.useMasterKey(null);

    assertThatCode(service::backUpQuietly).doesNotThrowAnyException();
    assertThatThrownBy(service::backUp).isInstanceOf(StorageEncryptionNotReadyException.class);
    assertThat(service.getInfo().getBackups()).isEmpty();
  }

  @Test
  @DisplayName("starts a backup for an ADMIN only while it is on")
  void startsBackup() {
    final var off = this.service(this.properties(false, 2, null), CLOUD);
    assertThat(off.isEnabled()).isFalse();
    assertThatThrownBy(off::startBackup).isInstanceOf(ItemAlreadyExistException.class);
    assertThat(off.getInfo().getStore()).isNull();

    final var on = this.service();
    on.startBackup();

    verify(this.audit).record(eq(AuditActions.DATABASE_BACKUP_START), any());
    assertThat(on.list()).hasSize(1);
  }

  @Test
  @DisplayName("checks at start that the backup can run")
  void checksAtStart() {
    final var off = this.service(this.properties(null, 2, null), FS);
    assertThatCode(off::afterSingletonsInstantiated).doesNotThrowAnyException();
    final var on = this.service();
    assertThatCode(on::afterSingletonsInstantiated).doesNotThrowAnyException();

    final var keepingNone = this.service(this.properties(true, 0, null), FS);
    assertThatThrownBy(keepingNone::afterSingletonsInstantiated)
        .hasMessageContaining("REPSY_BACKUP_KEEP");

    final var byDefault = this.service(this.properties(null, 2, null), CLOUD);
    assertThatCode(byDefault::afterSingletonsInstantiated).doesNotThrowAnyException();
    assertThatThrownBy(byDefault::backUp)
        .isInstanceOf(UncheckedIOException.class)
        .hasMessageContaining("REPSY_BACKUP_S3_BUCKET");
    assertThat(byDefault.getInfo().getLastError()).contains("REPSY_BACKUP_S3_BUCKET");

    final var explicitlyOn = this.service(this.properties(true, 2, null), CLOUD);
    assertThatThrownBy(explicitlyOn::afterSingletonsInstantiated)
        .isInstanceOf(IllegalStateException.class);

    when(this.masterKeys.isEnabled()).thenReturn(false);
    final var withoutEncryption = this.service();
    assertThatThrownBy(withoutEncryption::afterSingletonsInstantiated)
        .hasMessageContaining("STORAGE_ENCRYPTION_ENABLED");
  }

  @Test
  @DisplayName("refuses a second backup while one runs")
  void oneAtATime() {
    final var service = this.service();
    this.dumper.during =
        () ->
            CompletableFuture.runAsync(
                    () -> {
                      assertThatThrownBy(service::backUp)
                          .isInstanceOf(ItemAlreadyExistException.class);
                      assertThatThrownBy(service::startBackup)
                          .isInstanceOf(ItemAlreadyExistException.class);
                      assertThat(service.getInfo().getRunning()).isTrue();
                    })
                .join();

    service.backUp();
    assertThat(this.dumper.dumps).isEqualTo(1);
  }

  /** Writes a fixed dump and keeps what it restores. */
  private static final class FakeDumper implements DatabaseDumper {

    private final List<String> restored = new ArrayList<>();
    private @Nullable String failure;
    private Runnable during = () -> {};
    private int dumps;

    @Override
    public String dialect() {
      return "h2";
    }

    @Override
    public void dump(final Path target) throws IOException {
      this.dumps++;
      this.during.run();
      if (this.failure != null) {
        throw new IOException(this.failure);
      }
      Files.writeString(target, DUMP);
    }

    @Override
    public void restore(final Path source) throws IOException {
      this.restored.add(Files.readString(source));
    }
  }
}
