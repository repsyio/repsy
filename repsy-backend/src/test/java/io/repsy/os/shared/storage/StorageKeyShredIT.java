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
import static org.assertj.core.api.Assertions.within;
import static org.springframework.http.HttpHeaders.AUTHORIZATION;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.repsy.libs.storage.core.dtos.StoragePath;
import io.repsy.libs.storage.gateway.encryption.format.ObjectHeader;
import io.repsy.libs.storage.gateway.encryption.strategies.EncryptedStorageStrategy;
import io.repsy.os.AbstractIT;
import io.repsy.os.shared.repo.entities.Repo;
import io.repsy.os.shared.storage.entities.RepoStorageKey;
import io.repsy.os.shared.storage.keys.RepoKeyProvider;
import io.repsy.os.shared.storage.repositories.RepoStorageKeyRepository;
import io.repsy.os.shared.storage.services.RepoStorageKeyService;
import io.repsy.os.shared.storage.services.RepoStorageKeyTxService;
import io.repsy.os.shared.storage.services.StorageMasterKeyService;
import io.repsy.protocols.shared.repo.dtos.RepoType;
import io.repsy.protocols.shared.storage.StorageStrategyRegistry;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;

/**
 * RPS-2952: crypto-shredding. The delete of a repository moves its objects to the trash and keeps
 * its keys; once the trash window is over, its keys are deleted, and what is left of its objects
 * anywhere cannot be decrypted.
 */
@DisplayName("Storage key shredding")
// The same properties as StorageEncryptionIT, StorageMasterKeyIT and HstsHeaderIT: one context.
@TestPropertySource(
    properties = {"APP_HSTS_MAX_AGE=31536000", "repsy.storage.encryption.enabled=true"})
class StorageKeyShredIT extends AbstractIT {

  private static final String JAR = "com/example/shred/1.0/shred-1.0.jar";
  private static final Duration TRASH_RETENTION = Duration.ofDays(7);

  @Autowired private RepoStorageKeyService repoStorageKeyService;
  @Autowired private RepoStorageKeyTxService repoStorageKeyTxService;
  @Autowired private StorageMasterKeyService storageMasterKeyService;
  @Autowired private RepoStorageKeyRepository repoStorageKeyRepository;
  @Autowired private RepoKeyProvider repoKeyProvider;
  @Autowired private StorageStrategyRegistry registry;
  @Autowired private JdbcTemplate jdbcTemplate;

  private Repo repo;

  @AfterEach
  void deleteKeys() {
    if (this.repo != null) {
      this.repoStorageKeyRepository.deleteAll(this.keys());
    }
  }

  private List<RepoStorageKey> keys() {
    this.entityManager.flush();
    this.entityManager.clear();
    return this.repoStorageKeyRepository.findAllByRepoIdOrderByCreatedAtAscIdAsc(this.repo.getId());
  }

  /** Seeds a repository with one object and answers the stored object, as it is on disk. */
  private byte[] seedObject(final String name) throws IOException {
    this.repo = this.seedRepo(RepoType.MAVEN, uniqueRepoName(name));
    ((EncryptedStorageStrategy) this.registry.get(RepoType.MAVEN))
        .write(
            this.repo.getName(),
            StoragePath.of(this.repo.getId(), JAR),
            new ByteArrayInputStream(JAR.getBytes(StandardCharsets.UTF_8)));

    try (Stream<Path> walk = Files.walk(storageDirOf(this.repo))) {
      final var file = walk.filter(Files::isRegularFile).findFirst().orElseThrow();
      return Files.readAllBytes(file);
    }
  }

  private static UUID keyIdOf(final byte[] stored) throws IOException {
    try (InputStream in = new ByteArrayInputStream(stored)) {
      return ObjectHeader.parse(in.readNBytes(ObjectHeader.LENGTH)).keyId();
    }
  }

  private int auditEvents(final String action, final String targetName) {
    this.entityManager.flush();
    final Integer count =
        this.jdbcTemplate.queryForObject(
            "select count(*) from audit_event where action = ? and target_name = ?",
            Integer.class,
            action,
            targetName);
    return count == null ? 0 : count;
  }

  @Test
  @DisplayName("the keys of a deleted repository are shredded after the trash window, not before")
  void keysAreShreddedAfterTheTrashWindow() throws Exception {
    final var stored = this.seedObject("shred");
    final var keyId = keyIdOf(stored);

    this.mockMvc
        .perform(
            delete("/api/repos/{repo}", this.repo.getName())
                .header(AUTHORIZATION, this.adminBearerToken())
                .with(apiPort()))
        .andExpect(status().isNoContent());

    // Soft delete: the objects are in the trash and their key is kept for the trash window.
    final var kept = this.keys();
    assertThat(kept).singleElement().satisfies(key -> assertThat(key.getId()).isEqualTo(keyId));
    assertThat(kept.getFirst().getShredAfter())
        .isCloseTo(Instant.now().plus(TRASH_RETENTION), within(1, ChronoUnit.MINUTES));
    assertThat(this.repoStorageKeyService.shredDueKeys(Instant.now())).isZero();
    assertThat(this.repoKeyProvider.getKey(keyId).keyId()).isEqualTo(keyId);
    final var strategy = (EncryptedStorageStrategy) this.registry.get(RepoType.MAVEN);
    assertThat(strategy.listTrash(StoragePath.of(this.repo.getId(), ""))).hasSize(1);

    // Hard purge: the trash window is over.
    assertThat(
            this.repoStorageKeyService.shredDueKeys(
                Instant.now().plus(TRASH_RETENTION).plus(Duration.ofDays(1))))
        .isEqualTo(1);

    assertThat(this.keys()).isEmpty();
    // RPS-2979: the storage of the repository, its trash included, is erased before its keys go.
    assertThat(storageDirOf(this.repo)).doesNotExist();
    assertThat(this.auditEvents("storage-key.shred", this.repo.getId().toString())).isEqualTo(1);
    // The key the stored object names is gone, from the database and from every cache: a copy of
    // the object, in the trash or in a backup, cannot be decrypted.
    assertThatThrownBy(() -> this.repoKeyProvider.getKey(keyId))
        .isInstanceOf(NoSuchElementException.class);
    assertThatThrownBy(
            () ->
                new RepoKeyProvider(this.repoStorageKeyTxService, this.storageMasterKeyService)
                    .getKey(keyId))
        .isInstanceOf(NoSuchElementException.class);
  }

  @Test
  @DisplayName("a repository that still exists keeps its keys")
  void existingRepositoryKeepsItsKeys() throws Exception {
    final var keyId = keyIdOf(this.seedObject("shred-kept"));
    this.repoStorageKeyRepository.updateShredAfter(
        this.repo.getId(), Instant.now().minus(Duration.ofDays(1)));

    assertThat(this.repoStorageKeyService.shredDueKeys(Instant.now())).isZero();

    assertThat(this.keys())
        .singleElement()
        .satisfies(
            key -> {
              assertThat(key.getId()).isEqualTo(keyId);
              assertThat(key.getShredAfter()).isNull();
            });
  }
}
