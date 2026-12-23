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
package io.repsy.libs.storage.gateway.encryption.strategies;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.repsy.libs.storage.core.dtos.StoragePath;
import io.repsy.libs.storage.gateway.encryption.exceptions.EncryptedObjectException;
import io.repsy.libs.storage.gateway.encryption.format.EncryptionAlgorithm;
import io.repsy.libs.storage.gateway.filesystem.services.FileSystemStorageStrategy;
import java.io.ByteArrayInputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** RPS-2951: the diagnostics read the header of one stored object without decrypting it. */
@DisplayName("Sample object header")
class SampleHeaderTest {

  @TempDir Path base;

  private final UUID repoId = UUID.randomUUID();
  private final InMemoryRepoKeyProvider keys = new InMemoryRepoKeyProvider();
  private EncryptedStorageStrategy storage;

  @BeforeEach
  void setUp() {
    this.storage =
        new EncryptedStorageStrategy(
            new FileSystemStorageStrategy(
                this.base.resolve("data").toString(),
                this.base.resolve("trash").toString(),
                Duration.ZERO),
            this.keys);
  }

  @Test
  @DisplayName("the header of a file deep in the repository names its key and algorithm")
  void readsTheHeaderOfANestedFile() throws Exception {
    this.storage.write(
        "repo",
        StoragePath.of(this.repoId, "com/acme/app/1.0/app-1.0.jar"),
        new ByteArrayInputStream(new byte[] {1, 2, 3}));

    final var header = this.storage.findSampleHeader(this.repoId, 10).orElseThrow();

    assertThat(header.keyId()).isEqualTo(this.keys.getCurrentKey(this.repoId).keyId());
    assertThat(header.algorithmId()).isEqualTo(EncryptionAlgorithm.AES256_GCM_HKDF_1MB.id());
  }

  @Test
  @DisplayName("an empty repository, or too few listings, gives no header")
  void noObjectNoHeader() throws Exception {
    this.storage.createDirectory(this.repoId.toString());
    assertThat(this.storage.findSampleHeader(this.repoId, 10)).isEmpty();

    this.storage.write(
        "repo",
        StoragePath.of(this.repoId, "a/b/c/file"),
        new ByteArrayInputStream(new byte[] {1}));
    assertThat(this.storage.findSampleHeader(this.repoId, 2)).isEmpty();
  }

  @Test
  @DisplayName("a stored object without a header is reported")
  void plaintextObjectIsReported() throws Exception {
    this.storage.write(
        "repo", StoragePath.of(this.repoId, "file"), new ByteArrayInputStream(new byte[] {1}));
    try (Stream<Path> files = Files.walk(this.base.resolve("data"))) {
      final var stored = files.filter(Files::isRegularFile).findFirst().orElseThrow();
      Files.write(stored, new byte[40]);
    }

    assertThatThrownBy(() -> this.storage.findSampleHeader(this.repoId, 10))
        .isInstanceOf(EncryptedObjectException.class);
  }
}
