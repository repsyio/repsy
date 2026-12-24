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

import io.repsy.libs.storage.core.dtos.StoragePath;
import io.repsy.libs.storage.gateway.encryption.dtos.TrashEntry;
import io.repsy.libs.storage.gateway.encryption.format.ObjectHeader;
import io.repsy.libs.storage.gateway.encryption.strategies.EncryptedStorageStrategy;
import io.repsy.os.AbstractIT;
import io.repsy.os.shared.crypto.CryptoProperties;
import io.repsy.os.shared.repo.entities.Repo;
import io.repsy.os.shared.repo.services.RepoTxService;
import io.repsy.os.shared.storage.configs.StorageEncryptionProperties;
import io.repsy.os.shared.storage.configs.StorageMigrationProperties;
import io.repsy.os.shared.storage.keys.RepoKeyProvider;
import io.repsy.os.shared.storage.repositories.RepoStorageKeyRepository;
import io.repsy.os.shared.storage.services.RepoStorageKeyService;
import io.repsy.os.shared.storage.services.RepoStorageKeyTxService;
import io.repsy.os.shared.storage.services.RepoStorageRekeyService;
import io.repsy.os.shared.storage.services.StorageMasterKeyService;
import io.repsy.os.shared.storage.services.StorageMasterKeyTxService;
import io.repsy.protocols.shared.repo.dtos.RepoType;
import io.repsy.protocols.shared.storage.StorageStrategyRegistry;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;

/**
 * RPS-2979: the trash of the encrypted storage lies inside the repository, under encrypted names. A
 * delete leaves no repository type, deletion date or time in plaintext in the storage; the purge, a
 * restore, a rotation of the master key and a rekey of the repository work on that layout.
 */
@DisplayName("Trash of the encrypted storage")
// The same properties as StorageEncryptionIT, StorageMasterKeyIT and HstsHeaderIT: one context.
@TestPropertySource(
    properties = {"APP_HSTS_MAX_AGE=31536000", "repsy.storage.encryption.enabled=true"})
class EncryptedTrashIT extends AbstractIT {

  private static final String JAR = "com/example/trash/1.0/trash-1.0.jar";
  private static final String POM = "com/example/trash/1.0/trash-1.0.pom";
  private static final String NOTES = "notes.txt";
  private static final List<String> PATHS = List.of(JAR, POM, NOTES);
  private static final SecureRandom RANDOM = new SecureRandom();

  /** A stored segment: an AES-SIV name, a hashed name or its name record. */
  private static final Pattern OPAQUE_SEGMENT = Pattern.compile("[A-Za-z0-9_~-]+(\\.name)?");

  @Autowired private StorageStrategyRegistry registry;
  @Autowired private RepoKeyProvider repoKeyProvider;
  @Autowired private ObjectProvider<RepoKeyProvider> repoKeyProviders;
  @Autowired private RepoStorageKeyRepository repoStorageKeyRepository;
  @Autowired private RepoStorageKeyTxService repoStorageKeyTxService;
  @Autowired private RepoStorageKeyService repoStorageKeyService;
  @Autowired private StorageMasterKeyService storageMasterKeyService;
  @Autowired private StorageMasterKeyTxService storageMasterKeyTxService;
  @Autowired private RepoTxService repoTxService;

  @TempDir private Path tempDir;

  private Repo repo;

  @AfterEach
  void deleteKeys() {
    if (this.repo != null) {
      this.repoKeyProvider.endRekey(this.repo.getId());
      this.repoStorageKeyRepository.deleteAll(
          this.repoStorageKeyRepository.findAllByRepoIdOrderByCreatedAtAscIdAsc(this.repo.getId()));
    }
  }

  private EncryptedStorageStrategy strategy() {
    return (EncryptedStorageStrategy) this.registry.get(RepoType.MAVEN);
  }

  private StoragePath pathOf(final String path) {
    return StoragePath.of(this.repo.getId(), path);
  }

  private void writeObjects(final String name) {
    this.repo = this.seedRepo(RepoType.MAVEN, uniqueRepoName(name));

    for (final var path : PATHS) {
      this.strategy()
          .write(
              this.repo.getName(),
              this.pathOf(path),
              new ByteArrayInputStream(path.getBytes(StandardCharsets.UTF_8)));
    }
  }

  private void assertReadable(final EncryptedStorageStrategy storage, final List<String> paths)
      throws IOException {
    for (final var path : paths) {
      try (InputStream in =
          storage.get(this.pathOf(path), this.repo.getName()).orElseThrow().getInputStream()) {
        assertThat(new String(in.readAllBytes(), StandardCharsets.UTF_8)).isEqualTo(path);
      }
    }
  }

  /** The stored files of the repository, relative to the storage of its type. */
  private List<String> storedKeys() throws IOException {
    final var typeRoot = storageDirOf(this.repo).getParent();

    try (Stream<Path> walk = Files.walk(typeRoot)) {
      return walk.filter(Files::isRegularFile)
          .map(typeRoot::relativize)
          .map(Path::toString)
          .filter(key -> key.contains(this.repo.getId().toString()))
          .toList();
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

  private List<TrashEntry> trash() {
    return this.strategy().listTrash(this.pathOf(""));
  }

  @Test
  @DisplayName("after a delete, the storage shows no trash, deletion date or time in any name")
  void deleteLeavesNoPlaintextPrefix() throws IOException {
    this.writeObjects("trash-names");

    this.strategy().delete(this.pathOf(POM));
    this.strategy().delete(this.pathOf("com/example/trash"));

    final var keys = this.storedKeys();
    final var repoId = this.repo.getId().toString();
    assertThat(keys)
        .hasSize(3)
        .allSatisfy(
            key -> {
              assertThat(key).startsWith(repoId + "/");
              assertThat(key.substring(repoId.length() + 1).split("/"))
                  .allMatch(segment -> OPAQUE_SEGMENT.matcher(segment).matches());
            });
    assertThat(String.join("\n", keys))
        .doesNotContain(
            "trash", "maven", LocalDate.now(ZoneOffset.UTC).toString(), "example", "notes");
    assertThat(this.trash()).hasSize(2);
    assertThat(this.strategy().listDirectoryContents(this.pathOf("")))
        .extracting(item -> item.getName())
        .containsExactly("com/", NOTES);
  }

  @Test
  @DisplayName("a restore brings an entry back, and the purge erases the expired entries")
  void restoreAndPurge() throws Exception {
    this.writeObjects("trash-purge");
    this.strategy().delete(this.pathOf("com"));

    assertThat(this.strategy().get(this.pathOf(JAR), this.repo.getName())).isEmpty();
    assertThat(this.strategy().restore(this.pathOf(""), this.trash().getFirst().id())).isTrue();
    this.assertReadable(this.strategy(), PATHS);
    assertThat(this.trash()).isEmpty();

    this.strategy().delete(this.pathOf("com"));
    assertThat(this.strategy().clearTrash().get().filesDeleted()).isZero();
    assertThat(this.trash()).hasSize(1);

    final var expired =
        new EncryptedStorageStrategy(
            this.strategy().delegate(), this.repoKeyProvider, Duration.ZERO);
    assertThat(expired.clearTrash().get().filesDeleted()).isGreaterThanOrEqualTo(2);

    assertThat(this.trash()).isEmpty();
    assertThat(this.storedKeys()).hasSize(1);
    this.assertReadable(this.strategy(), List.of(NOTES));
  }

  @Test
  @DisplayName("after a rotation of the master key the trash is listed, restored and purged")
  void rotationKeepsTheTrash() throws Exception {
    this.writeObjects("trash-rotation");
    this.strategy().delete(this.pathOf(JAR));
    final var newKey = new byte[32];
    RANDOM.nextBytes(newKey);
    final var keys = new HashMap<String, String>();
    keys.put("storage", Base64.getEncoder().encodeToString(newKey));
    keys.put(StorageMasterKeyService.PREVIOUS_KEY_ID, TEST_STORAGE_ENCRYPT_KEY);
    final var rotated =
        new StorageMasterKeyService(
            this.storageMasterKeyTxService,
            new StorageEncryptionProperties(true, this.tempDir.resolve("none.txt")),
            new CryptoProperties(keys),
            "file-system",
            new StorageMigrationProperties(null));
    rotated.initialize();
    // One provider for the test and the purge: the purge runs on a thread of its own, which does
    // not see the keys of this test's transaction, only the ones the provider holds.
    final var rotatedKeys = new RepoKeyProvider(this.repoStorageKeyTxService, rotated);
    final var storage =
        new EncryptedStorageStrategy(this.strategy().delegate(), rotatedKeys, Duration.ofDays(7));

    final var entries = storage.listTrash(this.pathOf(""));
    assertThat(entries).hasSize(1);
    assertThat(storage.restore(this.pathOf(""), entries.getFirst().id())).isTrue();
    this.assertReadable(storage, PATHS);

    storage.delete(this.pathOf(NOTES));
    assertThat(
            new EncryptedStorageStrategy(this.strategy().delegate(), rotatedKeys, Duration.ZERO)
                .clearTrash()
                .get()
                .filesDeleted())
        .isGreaterThanOrEqualTo(1);
    assertThat(storage.listTrash(this.pathOf(""))).isEmpty();
  }

  @Test
  @DisplayName("a rekey moves the trash to the new key: it is listed, restored and purged")
  void rekeyMovesTheTrash() throws Exception {
    this.writeObjects("trash-rekey");
    this.strategy().delete(this.pathOf("com/example"));
    final var rekeys =
        new RepoStorageRekeyService(
            this.repoStorageKeyTxService,
            this.repoStorageKeyService,
            this.storageMasterKeyService,
            this.repoTxService,
            this.registry,
            this.repoKeyProviders,
            Runnable::run);

    final var newKeyId = rekeys.startRekey(this.repo.getName()).getKeyId();

    assertThat(this.repoKeyProvider.isRekeyed(this.repo.getId())).isFalse();
    assertThat(this.headerKeyIds()).hasSize(3).allMatch(newKeyId::equals);
    final var entries = this.trash();
    assertThat(entries).hasSize(1);
    assertThat(this.strategy().restore(this.pathOf(""), entries.getFirst().id())).isTrue();
    this.assertReadable(this.strategy(), PATHS);

    this.strategy().delete(this.pathOf(""));
    assertThat(this.strategy().listDirectoryContents(this.pathOf(""))).isEmpty();
    assertThat(
            new EncryptedStorageStrategy(
                    this.strategy().delegate(), this.repoKeyProvider, Duration.ZERO)
                .clearTrash()
                .get()
                .filesDeleted())
        .isGreaterThanOrEqualTo(3);
    assertThat(this.storedKeys()).isEmpty();
  }
}
