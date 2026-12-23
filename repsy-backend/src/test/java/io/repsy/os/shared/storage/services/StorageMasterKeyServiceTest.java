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
package io.repsy.os.shared.storage.services;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.repsy.core.error_handling.exceptions.ItemAlreadyExistException;
import io.repsy.os.generated.model.StorageEncryptionState;
import io.repsy.os.shared.crypto.CryptoProperties;
import io.repsy.os.shared.storage.configs.StorageEncryptionProperties;
import io.repsy.os.shared.storage.configs.StorageMigrationProperties;
import io.repsy.os.shared.storage.entities.RepoStorageKey;
import io.repsy.os.shared.storage.entities.StorageMasterKey;
import io.repsy.os.shared.storage.exceptions.StorageEncryptionNotReadyException;
import io.repsy.os.shared.storage.keys.LocalKeyWrapper;
import io.repsy.os.shared.storage.utils.RecoveryFileUtils;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Instant;
import java.util.Arrays;
import java.util.Base64;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.dao.DataIntegrityViolationException;

@DisplayName("Storage master key service")
class StorageMasterKeyServiceTest {

  private static final byte[] KEY = filled(1);
  private static final String KEY_BASE64 = Base64.getEncoder().encodeToString(KEY);

  @TempDir private Path tempDir;

  private StorageMasterKeyTxService txService;

  private static byte[] filled(final int value) {
    final var bytes = new byte[32];
    Arrays.fill(bytes, (byte) value);
    return bytes;
  }

  @BeforeEach
  void setUp() {
    this.txService = mock(StorageMasterKeyTxService.class);
    when(this.txService.findCurrentKey()).thenReturn(Optional.empty());
    when(this.txService.findNewestRepoKey()).thenReturn(Optional.empty());
  }

  private StorageMasterKeyService service(
      final boolean enabled, final String environmentKey, final @Nullable Path keyFile) {
    return new StorageMasterKeyService(
        this.txService,
        new StorageEncryptionProperties(enabled, keyFile),
        new CryptoProperties(
            environmentKey.isEmpty() ? Map.of() : Map.of("storage", environmentKey)),
        "file-system",
        new StorageMigrationProperties(null));
  }

  private static StorageMasterKey keyRecord(final byte[] key, final @Nullable Instant confirmed) {
    final var wrapper = new LocalKeyWrapper(key);
    final var stored = new StorageMasterKey();
    stored.setId(UUID.randomUUID());
    stored.setKeyId(wrapper.keyId());
    stored.setCheckValue(wrapper.wrap(filled(9)));
    stored.setSource(StorageMasterKey.SOURCE_ENVIRONMENT);
    stored.setCreatedAt(Instant.EPOCH);
    stored.setRecoveryConfirmedAt(confirmed);
    return stored;
  }

  @Test
  @DisplayName("does nothing while the encryption is off, and refuses the key page actions")
  void disabled() {
    final var service = this.service(false, KEY_BASE64, null);
    service.afterSingletonsInstantiated();

    assertThat(service.getInfo().getState()).isEqualTo(StorageEncryptionState.DISABLED);
    assertThat(service.isEnabled()).isFalse();
    assertThatThrownBy(service::generateKey)
        .isInstanceOf(ItemAlreadyExistException.class)
        .hasMessageContaining("storageEncryptionDisabled");
    assertThatThrownBy(service::requireWrapper)
        .isInstanceOf(StorageEncryptionNotReadyException.class);
    verify(this.txService, never()).findCurrentKey();
  }

  @Test
  @DisplayName("records the key of the environment at the first start and activates it")
  void recordsTheEnvironmentKey() {
    when(this.txService.createEnvironmentKey(anyString(), anyString()))
        .thenReturn(keyRecord(KEY, Instant.EPOCH));
    final var service = this.service(true, KEY_BASE64, null);

    service.initialize();

    assertThat(service.getInfo().getState()).isEqualTo(StorageEncryptionState.ACTIVE);
    assertThat(service.requireWrapper().keyId()).isEqualTo(RecoveryFileUtils.keyIdOf(KEY));
    verify(this.txService).markUnmarkedRepoKeys(RecoveryFileUtils.keyIdOf(KEY));
  }

  @Test
  @DisplayName("takes the record of another node that recorded the same key first")
  void losesTheRaceToAnotherNode() {
    when(this.txService.createEnvironmentKey(anyString(), anyString()))
        .thenThrow(new DataIntegrityViolationException("duplicate"));
    when(this.txService.findCurrentKey())
        .thenReturn(Optional.empty(), Optional.of(keyRecord(KEY, Instant.EPOCH)));
    final var service = this.service(true, KEY_BASE64, null);

    service.initialize();

    assertThat(service.getInfo().getState()).isEqualTo(StorageEncryptionState.ACTIVE);
  }

  @Test
  @DisplayName("refuses a first key that does not unwrap the repository keys stored before")
  void refusesAKeyThatDoesNotUnwrapOldKeys() {
    final var old = new RepoStorageKey();
    old.setWrappedKey(new LocalKeyWrapper(filled(2)).wrap(filled(3)));
    when(this.txService.findNewestRepoKey()).thenReturn(Optional.of(old));
    final var service = this.service(true, KEY_BASE64, null);

    assertThatThrownBy(service::initialize)
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("does not unwrap");
    verify(this.txService, never()).createEnvironmentKey(anyString(), anyString());
  }

  @Test
  @DisplayName("fails the start without a key when the storage holds encrypted data")
  void missingKeyWithData() {
    when(this.txService.findNewestRepoKey()).thenReturn(Optional.of(new RepoStorageKey()));
    final var service = this.service(true, "", this.tempDir.resolve("none.txt"));

    assertThatThrownBy(service::initialize)
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("master key is missing")
        .hasMessageContaining("none.txt");
  }

  @Test
  @DisplayName("fails the start on a key that is not base64 or a key file that is not valid")
  void invalidKeys() throws Exception {
    final var file = this.tempDir.resolve("bad.txt");
    ownerOnly(Files.writeString(file, "master-key: AAAA\n"));

    final var badEnvironment = this.service(true, "not base64!", null);
    final var badFile = this.service(true, "", file);

    assertThatThrownBy(badEnvironment::initialize)
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("STORAGE_ENCRYPT_KEY");
    assertThatThrownBy(badFile::initialize)
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("is not valid");
  }

  @Test
  @DisplayName("a generated key whose record fails leaves no key file behind")
  void generateRemovesTheFileWhenTheRecordFails() {
    when(this.txService.createPanelKey(anyString(), anyString()))
        .thenThrow(new IllegalStateException("database down"));
    final var file = this.tempDir.resolve("keys/master.txt");
    final var service = this.service(true, "", file);
    service.initialize();

    assertThatThrownBy(service::generateKey).hasMessageContaining("database down");
    assertThat(file).doesNotExist();
    assertThat(service.getInfo().getState()).isEqualTo(StorageEncryptionState.SETUP_REQUIRED);
  }

  @Test
  @DisplayName("refuses to generate a key with no key file, or over an existing key file")
  void generateNeedsAKeyFile() throws Exception {
    final var noFile = this.service(true, "", null);
    noFile.initialize();
    assertThatThrownBy(noFile::generateKey).hasMessageContaining("STORAGE_ENCRYPT_KEY_FILE");

    final var existing = this.tempDir.resolve("existing.txt");
    ownerOnly(Files.createFile(existing));
    final var withFile = this.service(true, "", existing);
    // An empty key file holds no key: the start fails before anything could overwrite it.
    assertThatThrownBy(withFile::initialize).hasMessageContaining("is not valid");
    assertThatThrownBy(() -> StorageMasterKeyService.writeKeyFile(existing, "x"))
        .hasMessageContaining("cannot be written");
  }

  @Test
  @DisplayName("a confirmed key is confirmed again without a change, and export needs a key")
  void confirmAndExport() {
    final var service = this.service(true, KEY_BASE64, null);

    final var notReady = this.service(true, "", null);
    notReady.initialize();
    assertThatThrownBy(notReady::exportRecoveryFile)
        .isInstanceOf(StorageEncryptionNotReadyException.class);
    assertThatThrownBy(() -> notReady.confirmRecovery("x"))
        .isInstanceOf(StorageEncryptionNotReadyException.class);

    when(this.txService.findCurrentKey()).thenReturn(Optional.of(keyRecord(KEY, Instant.EPOCH)));
    service.initialize();
    assertThat(service.confirmRecovery(RecoveryFileUtils.checksumOf(KEY)).getState())
        .isEqualTo(StorageEncryptionState.ACTIVE);
    verify(this.txService, never()).confirmRecovery(any());
    assertThat(RecoveryFileUtils.parse(service.exportRecoveryFile())).isEqualTo(KEY);
    verify(this.txService).recordRecoveryExport(RecoveryFileUtils.keyIdOf(KEY));
  }

  @Test
  @DisplayName("writes the key file 0600 in a new 0700 directory marked for no backup")
  void writesAnOwnerOnlyKeyFile() throws Exception {
    final var file = this.tempDir.resolve("keys/master.txt");

    StorageMasterKeyService.writeKeyFile(file, "content");

    assertThat(PosixFilePermissions.toString(Files.getPosixFilePermissions(file)))
        .isEqualTo("rw-------");
    assertThat(PosixFilePermissions.toString(Files.getPosixFilePermissions(file.getParent())))
        .isEqualTo("rwx------");
    assertThat(file.resolveSibling(StorageMasterKeyService.NO_BACKUP_MARKER)).exists();
    assertThat(file.resolveSibling("master.txt.tmp")).doesNotExist();
  }

  @Test
  @DisplayName("fails the start on a key file its group or others may read, without its content")
  void refusesAReadableKeyFile() throws Exception {
    final var file = this.tempDir.resolve("readable.txt");
    Files.writeString(file, RecoveryFileUtils.format(KEY, Instant.EPOCH));
    Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rw-r--r--"));
    final var service = this.service(true, "", file);

    assertThatThrownBy(service::initialize)
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("chmod 600")
        .hasMessageNotContaining(KEY_BASE64);

    Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rw-------"));
    when(this.txService.createEnvironmentKey(anyString(), anyString()))
        .thenReturn(keyRecord(KEY, Instant.EPOCH));
    service.initialize();
    assertThat(service.getInfo().getState()).isEqualTo(StorageEncryptionState.ACTIVE);
  }

  /** A key file as the server writes it: readable by its owner only, or the start refuses it. */
  private static Path ownerOnly(final Path file) throws IOException {
    if (file.getFileSystem().supportedFileAttributeViews().contains("posix")) {
      Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rw-------"));
    }
    return file;
  }
}
