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
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.http.HttpHeaders.AUTHORIZATION;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.repsy.libs.storage.core.dtos.StoragePath;
import io.repsy.libs.storage.gateway.encryption.strategies.EncryptedStorageStrategy;
import io.repsy.os.AbstractIT;
import io.repsy.os.shared.crypto.CryptoProperties;
import io.repsy.os.shared.repo.entities.Repo;
import io.repsy.os.shared.storage.configs.StorageEncryptionProperties;
import io.repsy.os.shared.storage.configs.StorageMigrationProperties;
import io.repsy.os.shared.storage.exceptions.StorageEncryptionNotReadyException;
import io.repsy.os.shared.storage.keys.RepoKeyProvider;
import io.repsy.os.shared.storage.repositories.RepoStorageKeyRepository;
import io.repsy.os.shared.storage.repositories.StorageMasterKeyRepository;
import io.repsy.os.shared.storage.services.RepoStorageKeyTxService;
import io.repsy.os.shared.storage.services.StorageMasterKeyService;
import io.repsy.os.shared.storage.services.StorageMasterKeyTxService;
import io.repsy.os.shared.storage.utils.RecoveryFileUtils;
import io.repsy.protocols.shared.repo.dtos.RepoType;
import io.repsy.protocols.shared.storage.StorageStrategyRegistry;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;

/**
 * RPS-2951: the master key of the storage encryption. The context has the encryption on with the
 * test master key in {@code STORAGE_ENCRYPT_KEY}, recorded at startup. The setup, wrong key and
 * recovery cases build a second {@link StorageMasterKeyService} over the same database, the way a
 * restart or a new installation would, and the first setup clears the key record inside the test
 * transaction, which is rolled back.
 */
@DisplayName("Storage master key")
// The same properties as StorageEncryptionIT and HstsHeaderIT, so the classes share one context.
@TestPropertySource(
    properties = {"APP_HSTS_MAX_AGE=31536000", "repsy.storage.encryption.enabled=true"})
class StorageMasterKeyIT extends AbstractIT {

  private static final String ROOT = "/api/storage-encryption";
  private static final String JAR = "com/example/recovery/1.0/recovery-1.0.jar";
  private static final SecureRandom RANDOM = new SecureRandom();

  @Autowired private StorageMasterKeyTxService txService;
  @Autowired private StorageMasterKeyRepository storageMasterKeyRepository;
  @Autowired private RepoStorageKeyRepository repoStorageKeyRepository;
  @Autowired private RepoStorageKeyTxService repoStorageKeyTxService;
  @Autowired private StorageStrategyRegistry storageStrategyRegistry;
  @Autowired private JdbcTemplate jdbcTemplate;

  @TempDir private Path tempDir;

  private Repo repo;

  @AfterEach
  void deleteKeys() {
    if (this.repo != null) {
      this.repoStorageKeyRepository.deleteAll(
          this.repoStorageKeyRepository.findAll().stream()
              .filter(key -> key.getRepoId().equals(this.repo.getId()))
              .toList());
    }
  }

  private StorageMasterKeyService newInstallation(final String environmentKey, final Path keyFile) {
    return new StorageMasterKeyService(
        this.txService,
        new StorageEncryptionProperties(true, keyFile),
        new CryptoProperties(
            environmentKey.isEmpty() ? Map.of() : Map.of("storage", environmentKey)),
        "file-system",
        new StorageMigrationProperties(null));
  }

  private int auditEvents(final String action) {
    // The events are saved through JPA in the test's transaction: flush them before counting.
    this.entityManager.flush();
    final Integer count =
        this.jdbcTemplate.queryForObject(
            "select count(*) from audit_event where action = ?", Integer.class, action);
    return count == null ? 0 : count;
  }

  private static String randomKey() {
    final var key = new byte[32];
    RANDOM.nextBytes(key);
    return Base64.getEncoder().encodeToString(key);
  }

  @Test
  @DisplayName("the key from STORAGE_ENCRYPT_KEY is recorded at startup and active")
  void environmentKeyIsActive() throws Exception {
    final var keyId =
        RecoveryFileUtils.keyIdOf(Base64.getDecoder().decode(TEST_STORAGE_ENCRYPT_KEY));

    this.mockMvc
        .perform(get(ROOT).header(AUTHORIZATION, this.adminBearerToken()).with(apiPort()))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.enabled").value(true))
        .andExpect(jsonPath("$.state").value("ACTIVE"))
        .andExpect(jsonPath("$.source").value("ENVIRONMENT"))
        .andExpect(jsonPath("$.keyId").value(keyId));
  }

  @Test
  @DisplayName("the key page is for an ADMIN only")
  void keyPageIsForAdmins() throws Exception {
    this.mockMvc
        .perform(get(ROOT).header(AUTHORIZATION, this.userBearerToken()).with(apiPort()))
        .andExpect(status().isForbidden());
    this.mockMvc
        .perform(
            get(ROOT + "/recovery-file")
                .header(AUTHORIZATION, this.userBearerToken())
                .with(apiPort()))
        .andExpect(status().isForbidden());
  }

  @Test
  @DisplayName("the recovery file is not cached, holds the key and is recorded without the key")
  void recoveryFileIsAudited() throws Exception {
    final int before = this.auditEvents("storage-key.recovery-export");

    final var response =
        this.mockMvc
            .perform(
                get(ROOT + "/recovery-file")
                    .header(AUTHORIZATION, this.adminBearerToken())
                    .with(apiPort()))
            .andExpect(status().isOk())
            .andExpect(header().string("Cache-Control", "no-store"))
            .andReturn()
            .getResponse();

    final var content = response.getContentAsString(StandardCharsets.UTF_8);
    assertThat(RecoveryFileUtils.parse(content))
        .isEqualTo(Base64.getDecoder().decode(TEST_STORAGE_ENCRYPT_KEY));
    assertThat(this.auditEvents("storage-key.recovery-export")).isEqualTo(before + 1);
    assertThat(
            this.jdbcTemplate.queryForList(
                "select cast(details as varchar) from audit_event where action ="
                    + " 'storage-key.recovery-export'",
                String.class))
        .noneMatch(details -> details != null && details.contains(TEST_STORAGE_ENCRYPT_KEY));
  }

  @Test
  @DisplayName("a key cannot be generated while one is set up, and a wrong checksum is refused")
  void activeKeyRefusesSetup() throws Exception {
    final var admin = this.adminBearerToken();

    this.mockMvc
        .perform(post(ROOT + "/actions/generate-key").header(AUTHORIZATION, admin).with(apiPort()))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("storageMasterKeyExists"));
    this.mockMvc
        .perform(
            post(ROOT + "/actions/confirm-recovery")
                .header(AUTHORIZATION, admin)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"checksum\":\"0000-0000-0000\"}")
                .with(apiPort()))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("storageRecoveryChecksumMismatch"));
  }

  @Test
  @DisplayName("the diagnostics count the repositories per master key and read a sample header")
  void diagnosticsReadASampleHeader() throws Exception {
    this.repo = this.seedRepo(RepoType.MAVEN, uniqueRepoName("enc-diag"));
    this.deploy(new byte[] {1, 2, 3, 4});

    this.mockMvc
        .perform(
            get(ROOT + "/diagnostics")
                .header(AUTHORIZATION, this.adminBearerToken())
                .with(apiPort()))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.masterKeys[0].repoCount").isNumber())
        .andExpect(jsonPath("$.sample.repoName").value(this.repo.getName()))
        .andExpect(jsonPath("$.sample.formatVersion").value(1));
  }

  private void deploy(final byte[] content) throws Exception {
    this.mockMvc
        .perform(
            put("/{repo}/{path}", this.repo.getName(), JAR)
                .header(AUTHORIZATION, this.adminProtocolBearerToken())
                .content(content)
                .with(protocolPort()))
        .andExpect(status().isOk());
  }

  @Nested
  @DisplayName("first setup in the panel")
  class FirstSetup {

    @Test
    @DisplayName("nothing is stored until the recovery file of the generated key is confirmed")
    void setupNeedsTheConfirmedRecoveryFile() throws Exception {
      // A new installation: no key record and no repository key (rolled back with the test).
      StorageMasterKeyIT.this.storageMasterKeyRepository.deleteAllInBatch();
      StorageMasterKeyIT.this.jdbcTemplate.update("delete from repo_storage_key");
      final var keyFile = StorageMasterKeyIT.this.tempDir.resolve("keys/master.txt");
      final var service = StorageMasterKeyIT.this.newInstallation("", keyFile);

      service.initialize();
      assertThat(service.getInfo().getState().getValue()).isEqualTo("SETUP_REQUIRED");
      assertThatThrownBy(service::requireWrapper)
          .isInstanceOf(StorageEncryptionNotReadyException.class);

      final int created = StorageMasterKeyIT.this.auditEvents("storage-key.create");
      final var info = service.generateKey();
      assertThat(info.getState().getValue()).isEqualTo("RECOVERY_PENDING");
      assertThat(info.getSource().getValue()).isEqualTo("PANEL");
      assertThat(StorageMasterKeyIT.this.auditEvents("storage-key.create")).isEqualTo(created + 1);
      assertThatThrownBy(service::requireWrapper)
          .isInstanceOf(StorageEncryptionNotReadyException.class);
      assertThat(Files.getPosixFilePermissions(keyFile))
          .extracting(Object::toString)
          .containsExactlyInAnyOrder("OWNER_READ", "OWNER_WRITE");
      assertThat(keyFile.resolveSibling(".repsy-no-backup")).exists();
      // The key file is on the local disk only: no storage strategy root holds it.
      assertThat(keyFile.startsWith(STORAGE_ROOT)).isFalse();

      final var recovery = service.exportRecoveryFile();
      final var key = RecoveryFileUtils.parse(recovery);
      assertThat(Files.readString(keyFile)).contains(RecoveryFileUtils.checksumOf(key));

      assertThat(service.confirmRecovery(RecoveryFileUtils.checksumOf(key)).getState().getValue())
          .isEqualTo("ACTIVE");
      assertThat(service.requireWrapper().keyId()).isEqualTo(info.getKeyId());

      // A restart reads the key from the key file and checks it against the record.
      final var restarted = StorageMasterKeyIT.this.newInstallation("", keyFile);
      restarted.initialize();
      assertThat(restarted.getInfo().getState().getValue()).isEqualTo("ACTIVE");
    }

    @Test
    @DisplayName("a start without the key fails once the installation has one")
    void missingKeyFailsTheStart() {
      final var service =
          StorageMasterKeyIT.this.newInstallation(
              "", StorageMasterKeyIT.this.tempDir.resolve("none.txt"));

      assertThatThrownBy(service::initialize)
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining("master key is missing")
          .hasMessageContaining(
              RecoveryFileUtils.keyIdOf(Base64.getDecoder().decode(TEST_STORAGE_ENCRYPT_KEY)));
    }
  }

  @Test
  @DisplayName("a wrong key fails the start, naming the expected key id")
  void wrongKeyFailsTheStart() {
    final var wrong = randomKey();
    final var service = this.newInstallation(wrong, this.tempDir.resolve("none.txt"));

    assertThatThrownBy(service::initialize)
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("master key is wrong")
        .hasMessageContaining(
            RecoveryFileUtils.keyIdOf(Base64.getDecoder().decode(TEST_STORAGE_ENCRYPT_KEY)))
        .hasMessageContaining(RecoveryFileUtils.keyIdOf(Base64.getDecoder().decode(wrong)))
        .hasMessageNotContaining(wrong);
  }

  @Test
  @DisplayName("a new installation with the recovery file reads the data of the old one")
  void recoveryFileReadsOldData() throws Exception {
    this.repo = this.seedRepo(RepoType.MAVEN, uniqueRepoName("enc-recovery"));
    final var content = new byte[70_000];
    RANDOM.nextBytes(content);
    this.deploy(content);

    final var recovery =
        this.mockMvc
            .perform(
                get(ROOT + "/recovery-file")
                    .header(AUTHORIZATION, this.adminBearerToken())
                    .with(apiPort()))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsString(StandardCharsets.UTF_8);

    // The new installation has no STORAGE_ENCRYPT_KEY: the recovery file is its key file, copied
    // in readable by its owner only, or the start refuses it.
    final var keyFile = this.tempDir.resolve("restored.txt");
    Files.writeString(keyFile, recovery);
    Files.setPosixFilePermissions(keyFile, PosixFilePermissions.fromString("rw-------"));
    final var restored = this.newInstallation("", keyFile);
    restored.initialize();

    final var oldStrategy =
        (EncryptedStorageStrategy) this.storageStrategyRegistry.get(RepoType.MAVEN);
    final var newStrategy =
        new EncryptedStorageStrategy(
            oldStrategy.delegate(), new RepoKeyProvider(this.repoStorageKeyTxService, restored));

    final var resource =
        newStrategy.get(StoragePath.of(this.repo.getId(), JAR), this.repo.getName()).orElseThrow();
    try (var in = resource.getInputStream()) {
      assertThat(in.readAllBytes()).isEqualTo(content);
    }
  }
}
