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
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.repsy.core.error_handling.exceptions.BadRequestException;
import io.repsy.core.error_handling.exceptions.ItemAlreadyExistException;
import io.repsy.os.generated.model.StorageEncryptionState;
import io.repsy.os.shared.crypto.CryptoProperties;
import io.repsy.os.shared.storage.configs.StorageEncryptionProperties;
import io.repsy.os.shared.storage.configs.StorageMigrationProperties;
import io.repsy.os.shared.storage.entities.StorageMasterKey;
import io.repsy.os.shared.storage.exceptions.StorageEncryptionNotReadyException;
import io.repsy.os.shared.storage.keys.KeyWrapper;
import io.repsy.os.shared.storage.keys.LocalKeyWrapper;
import io.repsy.os.shared.storage.utils.RecoveryFileUtils;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashMap;
import java.util.Optional;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * RPS-2952: the rotation of the storage master key, in the panel (a pending key file, its recovery
 * file, then the rewrap) and at startup ({@code STORAGE_ENCRYPT_KEY_PREVIOUS}). The rewrap itself
 * is the transaction service's, mocked here; {@code StorageKeyRotationIT} runs it on a database.
 */
@DisplayName("Storage master key rotation")
class StorageMasterKeyRotationTest {

  private static final byte[] OLD_KEY = filled(1);
  private static final byte[] NEW_KEY = filled(2);

  @TempDir private Path tempDir;

  private StorageMasterKeyTxService txService;
  private Path keyFile;

  private static byte[] filled(final int value) {
    final var bytes = new byte[32];
    Arrays.fill(bytes, (byte) value);
    return bytes;
  }

  private static String base64(final byte[] key) {
    return Base64.getEncoder().encodeToString(key);
  }

  private static StorageMasterKey keyRecord(final KeyWrapper wrapper, final String source) {
    final var stored = new StorageMasterKey();
    stored.setId(UUID.randomUUID());
    stored.setKeyId(wrapper.keyId());
    stored.setCheckValue(wrapper.wrap(filled(9)));
    stored.setSource(source);
    stored.setCreatedAt(Instant.EPOCH);
    stored.setRecoveryConfirmedAt(Instant.EPOCH);
    return stored;
  }

  @BeforeEach
  void setUp() {
    this.txService = mock(StorageMasterKeyTxService.class);
    this.keyFile = this.tempDir.resolve("keys/storage-master-key.txt");
    when(this.txService.findNewestRepoKey()).thenReturn(Optional.empty());
    when(this.txService.rotate(any(), any(), any(), anyString(), anyString()))
        .thenAnswer(
            invocation ->
                keyRecord(invocation.getArgument(2, KeyWrapper.class), invocation.getArgument(4)));
  }

  private StorageMasterKeyService service(
      final byte @Nullable [] environmentKey, final byte @Nullable [] previousKey) {
    final var keys = new HashMap<String, String>();

    if (environmentKey != null) {
      keys.put("storage", base64(environmentKey));
    }

    if (previousKey != null) {
      keys.put(StorageMasterKeyService.PREVIOUS_KEY_ID, base64(previousKey));
    }

    return new StorageMasterKeyService(
        this.txService,
        new StorageEncryptionProperties(true, this.keyFile),
        new CryptoProperties(keys),
        "file-system",
        new StorageMigrationProperties(null));
  }

  /** An installation whose key generated in the panel is {@link #OLD_KEY}, in the key file. */
  private StorageMasterKeyService panelInstallation() {
    StorageMasterKeyService.writeKeyFile(
        this.keyFile, RecoveryFileUtils.format(OLD_KEY, Instant.EPOCH));
    when(this.txService.findCurrentKey())
        .thenReturn(
            Optional.of(keyRecord(new LocalKeyWrapper(OLD_KEY), StorageMasterKey.SOURCE_PANEL)));
    final var service = this.service(null, null);
    service.initialize();
    return service;
  }

  private Path pendingFile() {
    return StorageMasterKeyService.pendingFileOf(this.keyFile);
  }

  private byte[] keyFileKey() throws Exception {
    return RecoveryFileUtils.parse(Files.readString(this.keyFile, StandardCharsets.UTF_8));
  }

  @Test
  @DisplayName("a rotation in the panel waits for the recovery file of the new key, then rewraps")
  void panelRotation() throws Exception {
    final var service = this.panelInstallation();
    final var oldKeyId = RecoveryFileUtils.keyIdOf(OLD_KEY);

    final var started = service.startRotation();

    final var pendingKeyId = started.getPendingKeyId();
    assertThat(pendingKeyId).isNotNull().isNotEqualTo(oldKeyId);
    assertThat(started.getKeyId()).isEqualTo(oldKeyId);
    assertThat(this.pendingFile()).exists();
    assertThat(service.recoveryKeyId()).isEqualTo(pendingKeyId);
    assertThat(service.withWrapper(KeyWrapper::keyId)).isEqualTo(oldKeyId);
    verify(this.txService).recordRotationStart(pendingKeyId);

    final var file = service.exportRecoveryFile();
    final var pendingKey = RecoveryFileUtils.parse(file);
    assertThat(RecoveryFileUtils.keyIdOf(pendingKey)).isEqualTo(pendingKeyId);
    verify(this.txService).recordRecoveryExport(pendingKeyId);

    assertThatThrownBy(() -> service.confirmRotation("0000-0000-0000"))
        .isInstanceOf(BadRequestException.class)
        .hasMessageContaining("storageRecoveryChecksumMismatch");
    verify(this.txService, never()).rotate(any(), any(), any(), anyString(), anyString());

    final var rotated = service.confirmRotation(RecoveryFileUtils.checksumOf(pendingKey));

    assertThat(rotated.getKeyId()).isEqualTo(pendingKeyId);
    assertThat(rotated.getPendingKeyId()).isNull();
    assertThat(rotated.getState()).isEqualTo(StorageEncryptionState.ACTIVE);
    assertThat(service.withWrapper(KeyWrapper::keyId)).isEqualTo(pendingKeyId);
    assertThat(this.pendingFile()).doesNotExist();
    assertThat(this.keyFileKey()).isEqualTo(pendingKey);
    verify(this.txService)
        .rotate(any(), any(), any(), anyString(), eq(StorageMasterKey.SOURCE_PANEL));
  }

  @Test
  @DisplayName("a rotation waits alone, and a cancel deletes its key")
  void cancelRotation() {
    final var service = this.panelInstallation();

    final var pendingKeyId = service.startRotation().getPendingKeyId();

    assertThatThrownBy(service::startRotation)
        .isInstanceOf(ItemAlreadyExistException.class)
        .hasMessageContaining("storageKeyRotationPending");

    final var cancelled = service.cancelRotation();

    assertThat(cancelled.getPendingKeyId()).isNull();
    assertThat(this.pendingFile()).doesNotExist();
    assertThat(service.recoveryKeyId()).isEqualTo(RecoveryFileUtils.keyIdOf(OLD_KEY));
    verify(this.txService).recordRotationCancel(pendingKeyId);
    assertThatThrownBy(service::cancelRotation)
        .isInstanceOf(ItemAlreadyExistException.class)
        .hasMessageContaining("storageKeyRotationNotPending");
    assertThatThrownBy(() -> service.confirmRotation("x"))
        .isInstanceOf(ItemAlreadyExistException.class)
        .hasMessageContaining("storageKeyRotationNotPending");
  }

  @Test
  @DisplayName("a key from the environment is not rotated in the panel")
  void environmentKeyIsNotRotatedInThePanel() {
    when(this.txService.findCurrentKey())
        .thenReturn(
            Optional.of(
                keyRecord(new LocalKeyWrapper(OLD_KEY), StorageMasterKey.SOURCE_ENVIRONMENT)));
    final var service = this.service(OLD_KEY, null);
    service.initialize();

    assertThatThrownBy(service::startRotation)
        .isInstanceOf(ItemAlreadyExistException.class)
        .hasMessageContaining("storageMasterKeyFromEnvironment");
  }

  @Test
  @DisplayName("no rotation before the master key is active")
  void noRotationBeforeSetup() {
    when(this.txService.findCurrentKey()).thenReturn(Optional.empty());
    final var service = this.service(null, null);
    service.initialize();

    assertThatThrownBy(service::startRotation)
        .isInstanceOf(StorageEncryptionNotReadyException.class);
    assertThatThrownBy(() -> service.withWrapper(KeyWrapper::keyId))
        .isInstanceOf(StorageEncryptionNotReadyException.class);
  }

  @Test
  @DisplayName("STORAGE_ENCRYPT_KEY_PREVIOUS rotates from the current key at startup")
  void environmentRotationAtStartup() {
    when(this.txService.findCurrentKey())
        .thenReturn(
            Optional.of(
                keyRecord(new LocalKeyWrapper(OLD_KEY), StorageMasterKey.SOURCE_ENVIRONMENT)));
    final var service = this.service(NEW_KEY, OLD_KEY);

    service.initialize();

    assertThat(service.getInfo().getKeyId()).isEqualTo(RecoveryFileUtils.keyIdOf(NEW_KEY));
    assertThat(service.getInfo().getState()).isEqualTo(StorageEncryptionState.ACTIVE);
    assertThat(service.withWrapper(KeyWrapper::keyId))
        .isEqualTo(RecoveryFileUtils.keyIdOf(NEW_KEY));
    verify(this.txService)
        .rotate(any(), any(), any(), anyString(), eq(StorageMasterKey.SOURCE_ENVIRONMENT));
  }

  @Test
  @DisplayName("a previous key that is no longer current changes nothing")
  void previousKeyAfterTheRotation() {
    when(this.txService.findCurrentKey())
        .thenReturn(
            Optional.of(
                keyRecord(new LocalKeyWrapper(NEW_KEY), StorageMasterKey.SOURCE_ENVIRONMENT)));
    final var service = this.service(NEW_KEY, OLD_KEY);

    service.initialize();

    assertThat(service.getInfo().getKeyId()).isEqualTo(RecoveryFileUtils.keyIdOf(NEW_KEY));
    verify(this.txService, never()).rotate(any(), any(), any(), anyString(), anyString());
  }

  @Test
  @DisplayName("a previous key that is not the current one does not let a wrong key in")
  void wrongPreviousKey() {
    when(this.txService.findCurrentKey())
        .thenReturn(
            Optional.of(
                keyRecord(new LocalKeyWrapper(OLD_KEY), StorageMasterKey.SOURCE_ENVIRONMENT)));
    final var service = this.service(NEW_KEY, filled(3));

    assertThatThrownBy(service::initialize)
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("wrong");
  }

  @Test
  @DisplayName("a rotation stopped after its rewrap puts the new key file in place at startup")
  void interruptedRotationFinishesAtStartup() throws Exception {
    StorageMasterKeyService.writeKeyFile(
        this.keyFile, RecoveryFileUtils.format(OLD_KEY, Instant.EPOCH));
    StorageMasterKeyService.writeKeyFile(
        this.pendingFile(), RecoveryFileUtils.format(NEW_KEY, Instant.EPOCH));
    when(this.txService.findCurrentKey())
        .thenReturn(
            Optional.of(keyRecord(new LocalKeyWrapper(NEW_KEY), StorageMasterKey.SOURCE_PANEL)));
    final var service = this.service(null, null);

    service.initialize();

    assertThat(this.pendingFile()).doesNotExist();
    assertThat(this.keyFileKey()).isEqualTo(NEW_KEY);
    assertThat(service.getInfo().getState()).isEqualTo(StorageEncryptionState.ACTIVE);
    assertThat(service.getInfo().getPendingKeyId()).isNull();
  }

  @Test
  @DisplayName("a rotation stopped before its rewrap still waits for its recovery file")
  void pendingRotationSurvivesARestart() {
    StorageMasterKeyService.writeKeyFile(
        this.pendingFile(), RecoveryFileUtils.format(NEW_KEY, Instant.EPOCH));
    final var service = this.panelInstallation();

    assertThat(service.getInfo().getKeyId()).isEqualTo(RecoveryFileUtils.keyIdOf(OLD_KEY));
    assertThat(service.getInfo().getPendingKeyId()).isEqualTo(RecoveryFileUtils.keyIdOf(NEW_KEY));
    assertThat(service.recoveryKeyId()).isEqualTo(RecoveryFileUtils.keyIdOf(NEW_KEY));
  }
}
