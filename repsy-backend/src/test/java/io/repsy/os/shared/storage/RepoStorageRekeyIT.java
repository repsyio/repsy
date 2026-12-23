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
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.repsy.libs.storage.core.dtos.StoragePath;
import io.repsy.libs.storage.gateway.encryption.format.ObjectHeader;
import io.repsy.libs.storage.gateway.encryption.strategies.EncryptedStorageStrategy;
import io.repsy.os.AbstractIT;
import io.repsy.os.shared.repo.entities.Repo;
import io.repsy.os.shared.repo.services.RepoTxService;
import io.repsy.os.shared.storage.entities.RepoStorageRekey;
import io.repsy.os.shared.storage.keys.RepoKeyProvider;
import io.repsy.os.shared.storage.repositories.RepoStorageKeyRepository;
import io.repsy.os.shared.storage.services.RepoStorageKeyService;
import io.repsy.os.shared.storage.services.RepoStorageKeyTxService;
import io.repsy.os.shared.storage.services.RepoStorageRekeyService;
import io.repsy.os.shared.storage.services.StorageMasterKeyService;
import io.repsy.protocols.shared.repo.dtos.RepoType;
import io.repsy.protocols.shared.storage.StorageStrategyRegistry;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;

/**
 * RPS-2952: the rekey of a repository gives it a new key and moves its objects, content and names,
 * to the new key in the background; reads go on during it and an interrupted rekey finishes after a
 * restart. The rekeys here run on the test thread, inside the test transaction, which is rolled
 * back: the service under test is built with an executor that runs nothing, or runs the task at
 * once.
 */
@DisplayName("Repository rekey")
// The same properties as StorageEncryptionIT, StorageMasterKeyIT and HstsHeaderIT: one context.
@TestPropertySource(
    properties = {"APP_HSTS_MAX_AGE=31536000", "repsy.storage.encryption.enabled=true"})
class RepoStorageRekeyIT extends AbstractIT {

  private static final List<String> PATHS =
      List.of(
          "com/example/rekey/1.0/rekey-1.0.jar",
          "com/example/rekey/1.0/rekey-1.0.pom",
          "com/example/rekey/2.0/rekey-2.0.jar",
          "com/example/other/1.0/other-1.0.jar",
          "notes.txt");
  private static final String WRITTEN_DURING = "com/example/rekey/3.0/rekey-3.0.jar";
  private static final int MOVED_BEFORE_STOP = 2;

  @Autowired private RepoStorageKeyTxService txService;
  @Autowired private RepoStorageKeyService repoStorageKeyService;
  @Autowired private StorageMasterKeyService storageMasterKeyService;
  @Autowired private RepoTxService repoTxService;
  @Autowired private StorageStrategyRegistry registry;
  @Autowired private ObjectProvider<RepoKeyProvider> repoKeyProviders;
  @Autowired private RepoKeyProvider repoKeyProvider;
  @Autowired private RepoStorageKeyRepository repoStorageKeyRepository;
  @Autowired private JdbcTemplate jdbcTemplate;

  private Repo repo;

  @AfterEach
  void endRekey() {
    if (this.repo != null) {
      this.repoKeyProvider.endRekey(this.repo.getId());
      this.repoStorageKeyRepository.deleteAll(
          this.repoStorageKeyRepository.findAllByRepoIdOrderByCreatedAtAscIdAsc(this.repo.getId()));
    }
  }

  private RepoStorageRekeyService service(final Executor executor) {
    return new RepoStorageRekeyService(
        this.txService,
        this.repoStorageKeyService,
        this.storageMasterKeyService,
        this.repoTxService,
        this.registry,
        this.repoKeyProviders,
        executor);
  }

  private EncryptedStorageStrategy strategy() {
    return (EncryptedStorageStrategy) this.registry.get(RepoType.MAVEN);
  }

  private StoragePath pathOf(final String path) {
    return StoragePath.of(this.repo.getId(), path);
  }

  private void write(final String path) {
    this.strategy()
        .write(
            this.repo.getName(),
            this.pathOf(path),
            new ByteArrayInputStream(path.getBytes(StandardCharsets.UTF_8)));
  }

  private void assertReadable(final List<String> paths) throws IOException {
    for (final var path : paths) {
      try (InputStream in =
          this.strategy()
              .get(this.pathOf(path), this.repo.getName())
              .orElseThrow()
              .getInputStream()) {
        assertThat(new String(in.readAllBytes(), StandardCharsets.UTF_8)).isEqualTo(path);
      }
    }
  }

  private List<UUID> headerKeyIds() throws IOException {
    final var keyIds = new ArrayList<UUID>();

    try (Stream<Path> walk = Files.walk(storageDirOf(this.repo))) {
      for (final var file : walk.filter(Files::isRegularFile).toList()) {
        try (InputStream in = Files.newInputStream(file)) {
          keyIds.add(ObjectHeader.parse(in.readNBytes(ObjectHeader.LENGTH)).keyId());
        }
      }
    }

    return keyIds;
  }

  private RepoStorageRekey newestRekey() {
    this.entityManager.flush();
    this.entityManager.clear();
    return this.txService.findNewestRekey(this.repo.getId()).orElseThrow();
  }

  @Test
  @DisplayName("an interrupted rekey keeps the data readable and finishes after a restart")
  void interruptedRekeyFinishesAfterRestart() throws Exception {
    this.repo = this.seedRepo(RepoType.MAVEN, uniqueRepoName("rekey"));
    PATHS.forEach(this::write);
    final var previousKeyId =
        this.txService.findCurrentKey(this.repo.getId()).orElseThrow().getId();

    // Started, but its background move does not run: the stop of the server is simulated below.
    final var info = this.service(task -> {}).startRekey(this.repo.getName());
    assertThat(info.getRekey()).isNotNull();
    final var newKeyId = info.getKeyId();
    assertThat(newKeyId).isNotEqualTo(previousKeyId);

    // A part of the objects is moved before the stop.
    final var moved = new AtomicInteger();
    this.strategy()
        .moveToCurrentNames(
            this.repo.getName(),
            this.pathOf(""),
            () -> moved.get() >= MOVED_BEFORE_STOP,
            moved::incrementAndGet);
    assertThat(moved).hasValue(MOVED_BEFORE_STOP);
    assertThat(this.headerKeyIds()).contains(previousKeyId, newKeyId);

    // Reads, listings and writes go on during the rekey.
    this.assertReadable(PATHS);
    assertThat(this.strategy().listDirectoryContents(this.pathOf("com/example/rekey/")))
        .extracting(item -> item.getName())
        .containsExactly("1.0/", "2.0/");
    this.write(WRITTEN_DURING);
    this.assertReadable(List.of(WRITTEN_DURING));
    this.mockMvc
        .perform(
            get("/api/repos/{repo}/storage-key", this.repo.getName())
                .header(AUTHORIZATION, this.adminBearerToken())
                .with(apiPort()))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.keyId").value(newKeyId.toString()))
        .andExpect(jsonPath("$.rekey.state").value("RUNNING"))
        .andExpect(jsonPath("$.rekey.previousKeyId").value(previousKeyId.toString()));
    this.mockMvc
        .perform(
            post("/api/repos/{repo}/storage-key/actions/rekey", this.repo.getName())
                .header(AUTHORIZATION, this.adminBearerToken())
                .with(apiPort()))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("storageRekeyRunning"));

    // The restart: the process forgets the rekey, and the new one takes it up from the database.
    this.repoKeyProvider.endRekey(this.repo.getId());
    final var restarted = this.service(Runnable::run);
    restarted.afterSingletonsInstantiated();
    assertThat(this.repoKeyProvider.isRekeyed(this.repo.getId())).isTrue();
    this.assertReadable(PATHS);
    restarted.resumeRekeys();

    final var rekey = this.newestRekey();
    assertThat(rekey.getState()).isEqualTo(RepoStorageRekey.STATE_DONE);
    assertThat(rekey.getFinishedAt()).isNotNull();
    assertThat(rekey.getMovedObjects()).isEqualTo(PATHS.size() - MOVED_BEFORE_STOP);
    assertThat(this.repoKeyProvider.isRekeyed(this.repo.getId())).isFalse();
    assertThat(this.txService.findKey(previousKeyId)).isEmpty();
    assertThat(this.headerKeyIds()).isNotEmpty().allMatch(newKeyId::equals);
    this.assertReadable(PATHS);
    this.assertReadable(List.of(WRITTEN_DURING));
    final Integer finished =
        this.jdbcTemplate.queryForObject(
            "select count(*) from audit_event where action = 'storage-key.rekey-finish'"
                + " and target_name = ?",
            Integer.class,
            this.repo.getName());
    assertThat(finished).isEqualTo(1);
  }

  @Test
  @DisplayName("a repository that has stored nothing has no key to replace")
  void repositoryWithoutKey() throws Exception {
    this.repo = this.seedRepo(RepoType.MAVEN, uniqueRepoName("rekey-empty"));
    // No key: the repository has stored nothing encrypted (rolled back with the test).
    this.jdbcTemplate.update("delete from repo_storage_key where repo_id = ?", this.repo.getId());

    this.mockMvc
        .perform(
            post("/api/repos/{repo}/storage-key/actions/rekey", this.repo.getName())
                .header(AUTHORIZATION, this.adminBearerToken())
                .with(apiPort()))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("storageRepoKeyMissing"));
    assertThat(this.repoKeyProvider.isRekeyed(this.repo.getId())).isFalse();
    this.mockMvc
        .perform(
            get("/api/repos/{repo}/storage-key", this.repo.getName())
                .header(AUTHORIZATION, this.adminBearerToken())
                .with(apiPort()))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.repoName").value(this.repo.getName()))
        .andExpect(jsonPath("$.keyId").doesNotExist());
  }

  @Test
  @DisplayName("only an admin rekeys a repository")
  void onlyAdmins() throws Exception {
    this.repo = this.seedRepo(RepoType.MAVEN, uniqueRepoName("rekey-role"));

    this.mockMvc
        .perform(
            post("/api/repos/{repo}/storage-key/actions/rekey", this.repo.getName())
                .header(AUTHORIZATION, this.userBearerToken())
                .with(apiPort()))
        .andExpect(status().isForbidden());
  }
}
