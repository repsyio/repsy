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
package io.repsy.os.shared.storage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.http.HttpHeaders.AUTHORIZATION;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.repsy.libs.storage.core.dtos.StoragePath;
import io.repsy.libs.storage.gateway.encryption.strategies.EncryptedStorageStrategy;
import io.repsy.os.AbstractIT;
import io.repsy.os.shared.crypto.CryptoProperties;
import io.repsy.os.shared.repo.entities.Repo;
import io.repsy.os.shared.storage.configs.StorageEncryptionProperties;
import io.repsy.os.shared.storage.configs.StorageMigrationProperties;
import io.repsy.os.shared.storage.entities.RepoStorageKey;
import io.repsy.os.shared.storage.keys.RepoKeyProvider;
import io.repsy.os.shared.storage.repositories.RepoStorageKeyRepository;
import io.repsy.os.shared.storage.repositories.StorageMasterKeyRepository;
import io.repsy.os.shared.storage.services.RepoStorageKeyTxService;
import io.repsy.os.shared.storage.services.StorageMasterKeyService;
import io.repsy.os.shared.storage.services.StorageMasterKeyTxService;
import io.repsy.os.shared.storage.utils.RecoveryFileUtils;
import io.repsy.protocols.shared.repo.dtos.RepoType;
import io.repsy.protocols.shared.storage.StorageStrategyRegistry;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;

/**
 * RPS-2952: a rotation of the storage master key rewraps every repository key under the new key and
 * writes no object; the data stays readable with the new key alone. The rotations run on a second
 * {@link StorageMasterKeyService} over the same database, the way the restart with {@code
 * STORAGE_ENCRYPT_KEY_PREVIOUS} or an installation with a key file would, inside the test
 * transaction, which is rolled back.
 */
@DisplayName("Storage master key rotation")
// The same properties as StorageEncryptionIT, StorageMasterKeyIT and HstsHeaderIT: one context.
@TestPropertySource(
    properties = {"APP_HSTS_MAX_AGE=31536000", "repsy.storage.encryption.enabled=true"})
class StorageKeyRotationIT extends AbstractIT {

  private static final String ROOT = "/api/storage-encryption";
  private static final List<String> PATHS =
      List.of("com/example/rot/1.0/rot-1.0.jar", "com/example/rot/1.0/rot-1.0.pom", "notes.txt");
  private static final SecureRandom RANDOM = new SecureRandom();

  @Autowired private StorageMasterKeyTxService txService;
  @Autowired private StorageMasterKeyRepository storageMasterKeyRepository;
  @Autowired private RepoStorageKeyRepository repoStorageKeyRepository;
  @Autowired private RepoStorageKeyTxService repoStorageKeyTxService;
  @Autowired private StorageStrategyRegistry registry;
  @Autowired private JdbcTemplate jdbcTemplate;

  @TempDir private Path tempDir;

  private Repo repo;

  @AfterEach
  void deleteKeys() {
    if (this.repo != null) {
      this.repoStorageKeyRepository.deleteAll(
          this.repoStorageKeyRepository.findAllByRepoIdOrderByCreatedAtAscIdAsc(this.repo.getId()));
    }
  }

  private StorageMasterKeyService installation(final Map<String, String> keys, final Path keyFile) {
    return new StorageMasterKeyService(
        this.txService,
        new StorageEncryptionProperties(true, keyFile),
        new CryptoProperties(keys),
        "file-system",
        new StorageMigrationProperties(null));
  }

  private EncryptedStorageStrategy strategy() {
    return (EncryptedStorageStrategy) this.registry.get(RepoType.MAVEN);
  }

  private void writeObjects() {
    this.repo = this.seedRepo(RepoType.MAVEN, uniqueRepoName("rot"));

    for (final var path : PATHS) {
      this.strategy()
          .write(
              this.repo.getName(),
              StoragePath.of(this.repo.getId(), path),
              new ByteArrayInputStream(path.getBytes(StandardCharsets.UTF_8)));
    }
  }

  /** Every file of the repository with its size and modification time. */
  private Map<String, String> storedFiles() throws IOException {
    final var files = new TreeMap<String, String>();
    final var dir = storageDirOf(this.repo);

    try (Stream<Path> walk = Files.walk(dir)) {
      for (final var file : walk.filter(Files::isRegularFile).toList()) {
        files.put(
            dir.relativize(file).toString(),
            Files.size(file) + "@" + Files.getLastModifiedTime(file).toMillis());
      }
    }

    return files;
  }

  /** The objects as a storage with only {@code service}'s master key reads them. */
  private void assertReadableWith(final StorageMasterKeyService service) throws IOException {
    final var storage =
        new EncryptedStorageStrategy(
            this.strategy().delegate(), new RepoKeyProvider(this.repoStorageKeyTxService, service));

    for (final var path : PATHS) {
      try (var in =
          storage
              .get(StoragePath.of(this.repo.getId(), path), this.repo.getName())
              .orElseThrow()
              .getInputStream()) {
        assertThat(new String(in.readAllBytes(), StandardCharsets.UTF_8)).isEqualTo(path);
      }
    }
  }

  /** The wrapped keys of the repository as stored now; the entities themselves are rewrapped. */
  private List<String> wrappedKeys() {
    return this.repoStorageKeyRepository
        .findAllByRepoIdOrderByCreatedAtAscIdAsc(this.repo.getId())
        .stream()
        .map(RepoStorageKey::getWrappedKey)
        .toList();
  }

  private void assertRotated(
      final String oldKeyId, final String newKeyId, final List<String> before) {
    this.entityManager.flush();
    this.entityManager.clear();
    final var after =
        this.repoStorageKeyRepository.findAllByRepoIdOrderByCreatedAtAscIdAsc(this.repo.getId());

    assertThat(after)
        .isNotEmpty()
        .hasSameSizeAs(before)
        .allMatch(key -> newKeyId.equals(key.getMasterKeyId()));
    assertThat(after).extracting(RepoStorageKey::getWrappedKey).doesNotContainAnyElementsOf(before);
    assertThat(this.txService.findCurrentKey().orElseThrow().getKeyId()).isEqualTo(newKeyId);
    assertThat(this.storageMasterKeyRepository.findAll())
        .filteredOn(key -> key.getKeyId().equals(oldKeyId))
        .singleElement()
        .satisfies(key -> assertThat(key.getRetiredAt()).isNotNull());
    final Integer rotations =
        this.jdbcTemplate.queryForObject(
            "select count(*) from audit_event where action = 'storage-key.rotate'"
                + " and target_name = ?",
            Integer.class,
            newKeyId);
    assertThat(rotations).isEqualTo(1);
  }

  private static String randomKey() {
    final var key = new byte[32];
    RANDOM.nextBytes(key);
    return Base64.getEncoder().encodeToString(key);
  }

  @Test
  @DisplayName("STORAGE_ENCRYPT_KEY_PREVIOUS rotates at startup, writes no object, keeps the data")
  void environmentRotation() throws Exception {
    this.writeObjects();
    final var before = this.wrappedKeys();
    final var files = this.storedFiles();
    final var oldKeyId =
        RecoveryFileUtils.keyIdOf(Base64.getDecoder().decode(TEST_STORAGE_ENCRYPT_KEY));
    final var newKey = randomKey();
    final var keys = new HashMap<String, String>();
    keys.put("storage", newKey);
    keys.put(StorageMasterKeyService.PREVIOUS_KEY_ID, TEST_STORAGE_ENCRYPT_KEY);

    final var rotated = this.installation(keys, this.tempDir.resolve("none.txt"));
    rotated.initialize();

    final var newKeyId = RecoveryFileUtils.keyIdOf(Base64.getDecoder().decode(newKey));
    assertThat(rotated.getInfo().getKeyId()).isEqualTo(newKeyId);
    this.assertRotated(oldKeyId, newKeyId, before);
    assertThat(this.storedFiles()).isEqualTo(files);
    this.assertReadableWith(rotated);
  }

  @Test
  @DisplayName(
      "a rotation in the panel needs the new recovery file, then rewraps and keeps the data")
  void panelRotation() throws Exception {
    this.writeObjects();
    final var before = this.wrappedKeys();
    final var files = this.storedFiles();
    final var oldKey = Base64.getDecoder().decode(TEST_STORAGE_ENCRYPT_KEY);
    final var keyFile = this.tempDir.resolve("keys/storage-master-key.txt");
    // An installation that keeps the same key in a key file, as the panel does.
    Files.createDirectories(keyFile.getParent());
    Files.writeString(keyFile, RecoveryFileUtils.format(oldKey, Instant.now()));
    Files.setPosixFilePermissions(keyFile, PosixFilePermissions.fromString("rw-------"));
    final var panel = this.installation(Map.of(), keyFile);
    panel.initialize();

    final var pendingKeyId = panel.startRotation().getPendingKeyId();
    final var pendingKey = RecoveryFileUtils.parse(panel.exportRecoveryFile());
    final var rotated = panel.confirmRotation(RecoveryFileUtils.checksumOf(pendingKey));

    assertThat(rotated.getKeyId()).isEqualTo(pendingKeyId);
    assertThat(RecoveryFileUtils.parse(Files.readString(keyFile))).isEqualTo(pendingKey);
    this.assertRotated(RecoveryFileUtils.keyIdOf(oldKey), pendingKeyId, before);
    assertThat(this.storedFiles()).isEqualTo(files);
    this.assertReadableWith(panel);

    // A restart with the key file alone reads the data.
    final var restarted = this.installation(Map.of(), keyFile);
    restarted.initialize();
    this.assertReadableWith(restarted);
  }

  @Test
  @DisplayName("a key from STORAGE_ENCRYPT_KEY is not rotated in the panel")
  void environmentKeyIsNotRotatedInThePanel() throws Exception {
    this.mockMvc
        .perform(
            post(ROOT + "/actions/start-rotation")
                .header(AUTHORIZATION, this.adminBearerToken())
                .with(apiPort()))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("storageMasterKeyFromEnvironment"));
    this.mockMvc
        .perform(
            post(ROOT + "/actions/confirm-rotation")
                .header(AUTHORIZATION, this.adminBearerToken())
                .contentType("application/json")
                .content("{\"checksum\":\"0000-0000-0000\"}")
                .with(apiPort()))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("storageMasterKeyFromEnvironment"));
    this.mockMvc
        .perform(
            post(ROOT + "/actions/cancel-rotation")
                .header(AUTHORIZATION, this.adminBearerToken())
                .with(apiPort()))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("storageKeyRotationNotPending"));
    this.mockMvc
        .perform(
            post(ROOT + "/actions/start-rotation")
                .header(AUTHORIZATION, this.userBearerToken())
                .with(apiPort()))
        .andExpect(status().isForbidden());
  }
}
