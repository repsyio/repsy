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

import io.repsy.core.error_handling.exceptions.BadRequestException;
import io.repsy.core.error_handling.exceptions.ItemAlreadyExistException;
import io.repsy.os.generated.model.StorageEncryptionInfo;
import io.repsy.os.generated.model.StorageEncryptionState;
import io.repsy.os.generated.model.StorageMasterKeySource;
import io.repsy.os.shared.constants.ErrorConstants;
import io.repsy.os.shared.crypto.CryptoProperties;
import io.repsy.os.shared.crypto.SecretCipherException;
import io.repsy.os.shared.crypto.SecretCipherService;
import io.repsy.os.shared.storage.configs.StorageEncryptionConfig;
import io.repsy.os.shared.storage.configs.StorageEncryptionProperties;
import io.repsy.os.shared.storage.entities.StorageMasterKey;
import io.repsy.os.shared.storage.exceptions.StorageEncryptionNotReadyException;
import io.repsy.os.shared.storage.keys.KeyWrapper;
import io.repsy.os.shared.storage.keys.LocalKeyWrapper;
import io.repsy.os.shared.storage.utils.RecoveryFileUtils;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Arrays;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;

/**
 * The master key of the storage encryption (RPS-2951, epic RPS-2948).
 *
 * <p>The key comes from {@code STORAGE_ENCRYPT_KEY}, or else from the key file ({@code
 * STORAGE_ENCRYPT_KEY_FILE}), which an ADMIN fills by generating the key on the key page at the
 * first setup. The database holds only its id and a check value, so at startup, once the database
 * is migrated and before any request is served:
 *
 * <ul>
 *   <li>a key that is not the one the installation was set up with fails the start, naming both key
 *       ids, and so does a missing key once the installation has one;
 *   <li>a key found at the first start is recorded, and the data keys of RPS-2950 are unwrapped
 *       with it first, so a wrong key is refused there too;
 *   <li>with no key and nothing encrypted yet, the instance starts in {@code SETUP_REQUIRED}: the
 *       storage refuses every read and write until an ADMIN generates the key and confirms its
 *       recovery file ({@code RECOVERY_PENDING}, then {@code ACTIVE}).
 * </ul>
 *
 * <p>The key itself is held in memory by a {@link KeyWrapper}, and leaves the process only as the
 * recovery file an ADMIN downloads.
 */
@Service
@Slf4j
public class StorageMasterKeyService implements SmartInitializingSingleton {

  private static final SecureRandom RANDOM = new SecureRandom();

  /** The marker of the key directory: backup and migration tools leave the directory out. */
  static final String NO_BACKUP_MARKER = ".repsy-no-backup";

  private static final String NO_BACKUP_TEXT =
      """
      This directory holds the master key of the Repsy storage encryption (RPS-2951).
      Do not back it up or migrate it with the data: a copy of the key next to the data defeats
      the encryption. Keep the recovery file offline instead.
      """;
  private static final int CHECK_VALUE_LENGTH = 32;
  private static final String RESTORE_HINT =
      "Set STORAGE_ENCRYPT_KEY to the master-key of its recovery file, or copy the recovery file"
          + " to %s (STORAGE_ENCRYPT_KEY_FILE).";

  private final StorageMasterKeyTxService txService;
  private final boolean enabled;
  private final @Nullable String environmentKey;
  private final @Nullable Path keyFile;

  private final AtomicReference<@Nullable KeyWrapper> wrapper = new AtomicReference<>();
  private final AtomicReference<@Nullable StorageMasterKey> keyRecord = new AtomicReference<>();

  /** The master key read at startup or generated, kept for the recovery file only. */
  private final AtomicReference<byte @Nullable []> masterKey = new AtomicReference<>();

  public StorageMasterKeyService(
      final StorageMasterKeyTxService txService,
      final StorageEncryptionProperties properties,
      final CryptoProperties cryptoProperties,
      @Value("${os.app.storage.backend:file-system}") final String storageBackend) {
    this.txService = txService;
    this.enabled =
        StorageEncryptionConfig.EnabledCondition.isOn(properties.enabled(), storageBackend);
    final var configured = cryptoProperties.keys().get(SecretCipherService.STORAGE_KEY_ID);
    this.environmentKey = configured == null || configured.isBlank() ? null : configured;
    this.keyFile = properties.keyFile();
  }

  /** Checks the master key once every bean exists, so a wrong key fails the start. */
  @Override
  public void afterSingletonsInstantiated() {
    this.initialize();
  }

  /**
   * Loads the master key and checks it against the record of the installation.
   *
   * @throws IllegalStateException when the encryption is on and the key is missing or wrong; the
   *     message says which key the installation expects and how to restore it
   */
  public synchronized void initialize() {
    if (!this.enabled) {
      return;
    }

    final var loaded = this.loadKey();
    final var current = this.txService.findCurrentKey();

    if (current.isPresent()) {
      this.activate(loaded, current.get());
    } else {
      this.setUpFromEnvironment(loaded);
    }
  }

  /** The wrapper of the master key, while the encryption is {@code ACTIVE}. */
  public KeyWrapper requireWrapper() {
    final var current = this.wrapper.get();

    if (current == null || this.state() != StorageEncryptionState.ACTIVE) {
      throw new StorageEncryptionNotReadyException();
    }

    return current;
  }

  public boolean isEnabled() {
    return this.enabled;
  }

  public StorageEncryptionInfo getInfo() {
    final var info = new StorageEncryptionInfo().enabled(this.enabled).state(this.state());
    final var current = this.keyRecord.get();

    if (current != null) {
      info.keyId(current.getKeyId())
          .source(StorageMasterKeySource.fromValue(current.getSource()))
          .createdAt(current.getCreatedAt())
          .recoveryConfirmedAt(current.getRecoveryConfirmedAt());
    }

    return info;
  }

  /**
   * Generates the master key at the first setup, writes it to the key file and records it. The key
   * is not used until its recovery file is confirmed.
   */
  public synchronized StorageEncryptionInfo generateKey() {
    this.checkEnabled();

    if (this.state() != StorageEncryptionState.SETUP_REQUIRED) {
      throw new ItemAlreadyExistException(ErrorConstants.STORAGE_MASTER_KEY_EXISTS);
    }

    final var file = this.requireKeyFile();
    final var key = new byte[RecoveryFileUtils.GENERATED_KEY_LENGTH];
    RANDOM.nextBytes(key);

    final var generated = new LocalKeyWrapper(key);
    writeKeyFile(file, RecoveryFileUtils.format(key, Instant.now()));

    try {
      this.keyRecord.set(this.txService.createPanelKey(generated.keyId(), checkValue(generated)));
    } catch (final RuntimeException e) {
      deleteQuietly(file);
      throw e;
    }

    this.wrapper.set(generated);
    this.masterKey.set(key);
    log.info("Storage master key {} generated in the panel", generated.keyId());

    return this.getInfo();
  }

  /** The recovery file of the master key; recorded in the audit log. */
  public String exportRecoveryFile() {
    this.checkEnabled();

    final var key = this.masterKey.get();
    final var current = this.keyRecord.get();

    if (key == null || current == null) {
      throw new StorageEncryptionNotReadyException();
    }

    this.txService.recordRecoveryExport(current.getKeyId());

    return RecoveryFileUtils.format(key, current.getCreatedAt());
  }

  /**
   * Confirms the recovery file of a key generated in the panel with the checksum it states, which
   * proves the file was saved. Confirming an active key again changes nothing.
   */
  public synchronized StorageEncryptionInfo confirmRecovery(final String checksum) {
    this.checkEnabled();

    final var key = this.masterKey.get();
    final var current = this.keyRecord.get();

    if (key == null || current == null) {
      throw new StorageEncryptionNotReadyException();
    }

    if (!RecoveryFileUtils.normalizeChecksum(checksum)
        .equals(RecoveryFileUtils.normalizeChecksum(RecoveryFileUtils.checksumOf(key)))) {
      throw new BadRequestException(ErrorConstants.STORAGE_RECOVERY_CHECKSUM_MISMATCH);
    }

    if (current.getRecoveryConfirmedAt() == null) {
      this.keyRecord.set(this.txService.confirmRecovery(current.getId()));
      log.info("Recovery file of storage master key {} confirmed", current.getKeyId());
    }

    return this.getInfo();
  }

  StorageEncryptionState state() {
    if (!this.enabled) {
      return StorageEncryptionState.DISABLED;
    }

    final var current = this.keyRecord.get();

    if (current == null) {
      return StorageEncryptionState.SETUP_REQUIRED;
    }

    return current.getRecoveryConfirmedAt() == null
        ? StorageEncryptionState.RECOVERY_PENDING
        : StorageEncryptionState.ACTIVE;
  }

  private void activate(final Optional<byte[]> loaded, final StorageMasterKey current) {
    final var key =
        loaded.orElseThrow(
            () ->
                new IllegalStateException(
                    ("The storage encryption is on, but its master key is missing: this"
                            + " installation was set up with master key %s. "
                            + RESTORE_HINT)
                        .formatted(current.getKeyId(), this.keyFileName())));
    final var candidate = new LocalKeyWrapper(key);

    if (!candidate.keyId().equals(current.getKeyId())
        || !unwraps(candidate, current.getCheckValue())) {
      throw new IllegalStateException(
          ("The storage master key is wrong: this installation was set up with master key %s,"
                  + " but the key given is %s. "
                  + RESTORE_HINT)
              .formatted(current.getKeyId(), candidate.keyId(), this.keyFileName()));
    }

    this.ready(candidate, key, current);
  }

  private void setUpFromEnvironment(final Optional<byte[]> loaded) {
    final var newest = this.txService.findNewestRepoKey();

    if (loaded.isEmpty()) {
      if (newest.isPresent()) {
        throw new IllegalStateException(
            ("The storage encryption is on and the storage holds encrypted data, but its master"
                    + " key is missing. "
                    + RESTORE_HINT)
                .formatted(this.keyFileName()));
      }

      log.warn(
          "The storage encryption is on but has no master key: an ADMIN has to set it up on the"
              + " key page (Security, Storage encryption). Until then nothing is stored.");
      return;
    }

    final var key = loaded.get();
    final var candidate = new LocalKeyWrapper(key);

    newest.ifPresent(
        repoKey -> {
          if (!unwraps(candidate, repoKey.getWrappedKey())) {
            throw new IllegalStateException(
                "The storage master key %s does not unwrap the repository keys stored before it:"
                        .formatted(candidate.keyId())
                    + " it is not the key they were written with.");
          }
        });

    StorageMasterKey created;

    try {
      created = this.txService.createEnvironmentKey(candidate.keyId(), checkValue(candidate));
    } catch (final DataIntegrityViolationException _) {
      // Another node of the same installation recorded the key first.
      created = this.txService.findCurrentKey().orElseThrow();
    }

    this.activate(loaded, created);
  }

  private void ready(final KeyWrapper candidate, final byte[] key, final StorageMasterKey current) {
    final int marked = this.txService.markUnmarkedRepoKeys(candidate.keyId());

    if (marked > 0) {
      log.info("Marked {} repository keys as wrapped by master key {}", marked, candidate.keyId());
    }

    this.wrapper.set(candidate);
    this.masterKey.set(key);
    this.keyRecord.set(current);
    log.info("Storage encryption on with master key {}", candidate.keyId());
  }

  private Optional<byte[]> loadKey() {
    final var environment = this.environmentKey;

    if (environment != null) {
      return Optional.of(decodeEnvironmentKey(environment));
    }

    final var file = this.keyFile;

    if (file == null || !Files.isRegularFile(file)) {
      return Optional.empty();
    }

    return Optional.of(readKeyFile(file));
  }

  private static byte[] decodeEnvironmentKey(final String environment) {
    try {
      return RecoveryFileUtils.decodeKey(environment);
    } catch (final IllegalArgumentException e) {
      throw new IllegalStateException("STORAGE_ENCRYPT_KEY: " + e.getMessage(), e);
    }
  }

  private static byte[] readKeyFile(final Path file) {
    checkOwnerOnly(file);

    try {
      return RecoveryFileUtils.parse(Files.readString(file, StandardCharsets.UTF_8));
    } catch (final IOException e) {
      throw new IllegalStateException(
          "The storage master key file %s cannot be read".formatted(file), e);
    } catch (final IllegalArgumentException e) {
      throw new IllegalStateException(
          "The storage master key file %s is not valid: %s".formatted(file, e.getMessage()), e);
    }
  }

  private void checkEnabled() {
    if (!this.enabled) {
      throw new ItemAlreadyExistException(ErrorConstants.STORAGE_ENCRYPTION_DISABLED);
    }
  }

  private Path requireKeyFile() {
    final var file = this.keyFile;

    if (file == null) {
      throw new IllegalStateException(
          "STORAGE_ENCRYPT_KEY_FILE is not set: the panel has nowhere to keep the key");
    }

    return file;
  }

  private String keyFileName() {
    return this.keyFile == null ? "the key file" : this.keyFile.toString();
  }

  private static String checkValue(final KeyWrapper wrapper) {
    final var value = new byte[CHECK_VALUE_LENGTH];
    RANDOM.nextBytes(value);

    return wrapper.wrap(value);
  }

  private static boolean unwraps(final KeyWrapper wrapper, final String wrapped) {
    try {
      final var unwrapped = wrapper.unwrap(wrapped);
      Arrays.fill(unwrapped, (byte) 0);
      return true;
    } catch (final SecretCipherException | IllegalArgumentException _) {
      return false;
    }
  }

  /**
   * Refuses a key file that its group or others may read, where the file system has POSIX
   * permissions: the master key would not be the owner's alone.
   */
  static void checkOwnerOnly(final Path file) {
    final Set<PosixFilePermission> permissions;

    try {
      permissions = Files.getPosixFilePermissions(file);
    } catch (final UnsupportedOperationException _) {
      return;
    } catch (final IOException e) {
      throw new IllegalStateException(
          "The storage master key file %s cannot be read".formatted(file), e);
    }

    if (permissions.stream().anyMatch(StorageMasterKeyService::isGroupOrOthers)) {
      throw new IllegalStateException(
          ("The storage master key file %s can be read by its group or by others (%s): make it"
                  + " readable by its owner only (chmod 600) and restart.")
              .formatted(file, PosixFilePermissions.toString(permissions)));
    }
  }

  private static boolean isGroupOrOthers(final PosixFilePermission permission) {
    return !permission.name().startsWith("OWNER_");
  }

  /**
   * Writes the key file on the local disk, never through a {@code StorageStrategy}, so it cannot
   * reach an object store: readable by its owner only (0600) from its creation, in a directory of
   * its owner (0700) when this creates it, through a temporary file and an atomic move, and never
   * over a file that exists. A new directory gets the marker {@value #NO_BACKUP_MARKER}, which
   * tells backup and migration tools to leave it out.
   */
  static void writeKeyFile(final Path file, final String content) {
    try {
      final var parent = Objects.requireNonNull(file.toAbsolutePath().getParent());

      if (!Files.isDirectory(parent)) {
        createOwnerOnlyDirectory(parent);
        Files.writeString(parent.resolve(NO_BACKUP_MARKER), NO_BACKUP_TEXT, StandardCharsets.UTF_8);
      }

      if (Files.exists(file)) {
        throw new FileAlreadyExistsException(file.toString());
      }

      final var temp = parent.resolve(file.getFileName() + ".tmp");
      Files.deleteIfExists(temp);
      createOwnerOnlyFile(temp);
      Files.writeString(temp, content, StandardCharsets.UTF_8, StandardOpenOption.WRITE);
      Files.move(temp, file, StandardCopyOption.ATOMIC_MOVE);
    } catch (final IOException e) {
      throw new UncheckedIOException(
          "The storage master key file %s cannot be written".formatted(file), e);
    }
  }

  private static void createOwnerOnlyDirectory(final Path directory) throws IOException {
    if (isPosix(directory)) {
      Files.createDirectories(
          directory,
          PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
    } else {
      Files.createDirectories(directory);
      log.warn("No POSIX permissions for {}: keep the directory private", directory);
    }
  }

  private static void createOwnerOnlyFile(final Path file) throws IOException {
    if (isPosix(file.getParent())) {
      Files.createFile(
          file, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
    } else {
      Files.createFile(file);
      log.warn("No POSIX permissions for {}: keep its directory private", file);
    }
  }

  private static boolean isPosix(final @Nullable Path path) {
    final var existing = path == null ? null : nearestExisting(path);

    return existing != null
        && existing.getFileSystem().supportedFileAttributeViews().contains("posix");
  }

  private static @Nullable Path nearestExisting(final Path path) {
    Path current = path.toAbsolutePath();

    while (current != null && !Files.exists(current)) {
      current = current.getParent();
    }

    return current;
  }

  private static void deleteQuietly(final Path file) {
    try {
      Files.deleteIfExists(file);
    } catch (final IOException e) {
      log.warn("Cannot delete {}: {}", file, e.getMessage());
    }
  }
}
