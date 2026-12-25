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
package io.repsy.os.shared.storage.utils;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.repsy.libs.storage.core.dtos.StoragePath;
import io.repsy.libs.storage.core.exceptions.StorageUnavailableException;
import io.repsy.libs.storage.core.services.StorageStrategy;
import io.repsy.libs.storage.gateway.encryption.dtos.RepoKey;
import io.repsy.libs.storage.gateway.encryption.keys.AbstractRepoKeyProvider;
import io.repsy.libs.storage.gateway.encryption.strategies.EncryptedStorageStrategy;
import io.repsy.libs.storage.gateway.filesystem.services.FileSystemStorageStrategy;
import io.repsy.os.shared.storage.utils.StorageMigrationCopyUtils.Copy;
import io.repsy.os.shared.storage.utils.StorageMigrationCopyUtils.Tally;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.Resource;

/**
 * RPS-2970: the copy of a migration to encrypted storage, between two file system strategies, the
 * target behind the encryption decorator: every object verified, the cursor taken up, a sync that
 * copies only what changed and deletes what is gone, and the trash.
 */
@DisplayName("Storage migration copy")
class StorageMigrationCopyUtilsTest {

  private static final String REPO_NAME = "migrated";
  private static final Map<String, String> OBJECTS =
      Map.of(
          "com/example/a/1.0/a-1.0.jar", "jar of a",
          "com/example/a/1.0/a-1.0.pom", "pom of a",
          "com/example/b/2.0/b-2.0.jar", "jar of b",
          "notes.txt", "notes");

  @TempDir private Path dir;

  private final UUID repoId = UUID.randomUUID();
  private StorageStrategy source;
  private StorageStrategy targetStore;
  private EncryptedStorageStrategy target;

  @BeforeEach
  void setUp() {
    this.source = fileSystem("source");
    this.targetStore = fileSystem("target");
    this.target = new EncryptedStorageStrategy(this.targetStore, new MemoryKeys());
  }

  private FileSystemStorageStrategy fileSystem(final String name) {
    final var base = this.dir.resolve(name);
    return new FileSystemStorageStrategy(
        base.toString(), base.resolve("trash").toString(), Duration.ofDays(7));
  }

  private StoragePath path(final String relative) {
    return StoragePath.of(this.repoId, relative);
  }

  private void writeSource(final String relative, final String content) {
    this.source.write(REPO_NAME, this.path(relative), stream(content));
  }

  private static InputStream stream(final String content) {
    return new ByteArrayInputStream(content.getBytes(UTF_8));
  }

  private String readTarget(final StoragePath path) throws IOException {
    try (var in = this.target.get(path, REPO_NAME).orElseThrow().getInputStream()) {
      return new String(in.readAllBytes(), UTF_8);
    }
  }

  private Copy copy(final StorageStrategy to, final boolean sync, final Instant since) {
    return new Copy(this.source, to, REPO_NAME, sync, since, () -> false, _ -> {});
  }

  private static Tally newTally() {
    return new Tally(null, 0, 0, 0, 0, 0, 0);
  }

  private void copyRepo(final Copy copy, final Tally tally) {
    StorageMigrationCopyUtils.copyTree(copy, StoragePath.of(this.repoId, ""), tally);
  }

  private long storedFiles(final String root) throws IOException {
    try (Stream<Path> walk = Files.walk(this.dir.resolve(root))) {
      return walk.filter(Files::isRegularFile).count();
    }
  }

  @Test
  @DisplayName("a full copy copies and verifies every object, stored encrypted in the target")
  void fullCopyCopiesEveryObject() throws IOException {
    OBJECTS.forEach(this::writeSource);
    final var tally = newTally();

    this.copyRepo(this.copy(this.target, false, null), tally);

    assertThat(tally.getCopied()).isEqualTo(OBJECTS.size());
    assertThat(tally.getCopiedBytes())
        .isEqualTo(OBJECTS.values().stream().mapToLong(v -> v.getBytes(UTF_8).length).sum());
    assertThat(tally.getFailed()).isZero();
    assertThat(tally.getLastPath()).isEqualTo(this.path("notes.txt").getPath());

    for (final var entry : OBJECTS.entrySet()) {
      assertThat(this.readTarget(this.path(entry.getKey()))).isEqualTo(entry.getValue());
    }

    try (Stream<Path> walk = Files.walk(this.dir.resolve("target"))) {
      assertThat(walk.map(Path::toString))
          .isNotEmpty()
          .noneMatch(name -> name.contains("example") || name.contains("notes"));
    }
  }

  @Test
  @DisplayName("an interrupted copy goes on after its cursor and copies each object once")
  void interruptedCopyGoesOnAfterItsCursor() throws IOException {
    OBJECTS.forEach(this::writeSource);
    final var tally = newTally();
    final var handled = new AtomicInteger();
    final var interrupted =
        new Copy(
            this.source,
            this.target,
            REPO_NAME,
            false,
            null,
            () -> handled.get() >= 2,
            _ -> handled.incrementAndGet());

    this.copyRepo(interrupted, tally);

    assertThat(tally.getCopied()).isEqualTo(2);
    final var cursor = tally.getLastPath();
    assertThat(cursor).isNotNull();

    final var writes = new AtomicInteger();
    this.copyRepo(this.copy(counting(this.target, writes), false, null), tally);

    assertThat(tally.getCopied()).isEqualTo(OBJECTS.size());
    assertThat(writes).hasValue(OBJECTS.size() - 2);

    for (final var entry : OBJECTS.entrySet()) {
      assertThat(this.readTarget(this.path(entry.getKey()))).isEqualTo(entry.getValue());
    }
  }

  @Test
  @DisplayName("a sync copies what changed, keeps what did not and deletes what is gone")
  void syncCopiesOnlyWhatChanged() throws IOException {
    OBJECTS.forEach(this::writeSource);
    this.copyRepo(this.copy(this.target, false, null), newTally());
    final var since = Instant.now().plusSeconds(60);

    this.writeSource("notes.txt", "notes, longer now");
    this.writeSource("com/example/c/1.0/c-1.0.jar", "jar of c");
    this.source.delete(this.path("com/example/b/2.0/b-2.0.jar"));
    final var tally = newTally();

    this.copyRepo(this.copy(this.target, true, since), tally);

    assertThat(tally.getCopied()).isEqualTo(2);
    assertThat(tally.getUnchanged()).isEqualTo(2);
    assertThat(tally.getDeleted()).isEqualTo(1);
    assertThat(this.readTarget(this.path("notes.txt"))).isEqualTo("notes, longer now");
    assertThat(this.readTarget(this.path("com/example/c/1.0/c-1.0.jar"))).isEqualTo("jar of c");
    assertThat(this.target.get(this.path("com/example/b/2.0/b-2.0.jar"), REPO_NAME)).isEmpty();
  }

  @Test
  @DisplayName("a sync without a time copies again what the source wrote, whatever its size")
  void syncWithoutTimeCopiesAgain() {
    this.writeSource("notes.txt", "notes");
    this.copyRepo(this.copy(this.target, false, null), newTally());
    final var tally = newTally();

    this.copyRepo(this.copy(this.target, true, null), tally);

    assertThat(tally.getCopied()).isEqualTo(1);
    assertThat(tally.getUnchanged()).isZero();
  }

  @Test
  @DisplayName("a copy whose plaintext differs from the source is deleted and counted as failed")
  void mismatchIsDeletedAndCounted() {
    this.writeSource("notes.txt", "notes");
    final var tally = newTally();

    this.copyRepo(this.copy(corrupting(this.target), false, null), tally);

    assertThat(tally.getCopied()).isZero();
    assertThat(tally.getFailed()).isEqualTo(1);
    assertThat(tally.getError()).contains("notes.txt").contains("SHA-256");
    assertThat(this.target.get(this.path("notes.txt"), REPO_NAME)).isEmpty();
  }

  @Test
  @DisplayName("a target that cannot be reached stops the copy at its cursor")
  void unreachableTargetStopsTheCopy() {
    this.writeSource("notes.txt", "notes");
    final var tally = newTally();
    final var copy = this.copy(unreachable(this.target), false, null);

    assertThatThrownBy(() -> this.copyRepo(copy, tally))
        .isInstanceOf(StorageUnavailableException.class);
    assertThat(tally.getCopied()).isZero();
    assertThat(tally.getLastPath()).isNull();
  }

  @Test
  @DisplayName("the trash is copied into the target's trash, the deleted repositories' skipped")
  void trashGoesIntoTheTargetTrash() throws IOException {
    this.writeSource("old/old-1.0.jar", "old");
    this.source.delete(this.path("old/old-1.0.jar"));
    final var gone = UUID.randomUUID();
    this.source.write("gone", StoragePath.of(gone, "x.jar"), stream("gone"));
    this.source.delete(StoragePath.of(gone, "x.jar"));
    final var tally = newTally();

    StorageMigrationCopyUtils.copyTrash(
        this.copy(this.target, false, null), this.repoId::equals, tally);

    assertThat(tally.getCopied()).isEqualTo(1);
    assertThat(tally.getSkipped()).isEqualTo(1);
    assertThat(this.target.get(this.path("old/old-1.0.jar"), REPO_NAME)).isEmpty();
    assertThat(this.storedFiles("target")).isEqualTo(1);
    final var entries = this.target.listTrash(this.path(""));
    assertThat(entries).hasSize(1);
    assertThat(this.target.restore(this.path(""), entries.getFirst().id())).isTrue();
    assertThat(this.readTarget(this.path("old/old-1.0.jar"))).isEqualTo("old");
  }

  @Test
  @DisplayName("the original path of a trashed object names its repository")
  void originalPathOfTrashedObjects() {
    final var id = UUID.randomUUID();

    assertThat(StorageMigrationCopyUtils.originalPathOf("trash/2026-12-23/t/" + id + "/a/b.jar"))
        .map(StoragePath::getPath)
        .contains(id + "/a/b.jar");
    assertThat(StorageMigrationCopyUtils.originalPathOf("trash/2026-12-23/t/sbom/" + id + "/s"))
        .map(StoragePath::getPath)
        .contains("sbom/" + id + "/s");
    assertThat(StorageMigrationCopyUtils.originalPathOf("trash/2026-12-23/t/x")).isEmpty();
    assertThat(StorageMigrationCopyUtils.originalPathOf("trash/2026-12-23/t/a/b")).isEmpty();
  }

  /** The strategy, counting its writes. */
  private static StorageStrategy counting(
      final StorageStrategy target, final AtomicInteger writes) {
    return proxy(
        target,
        (name, args) -> {
          if ("write".equals(name)) {
            writes.incrementAndGet();
          }
          return Optional.empty();
        });
  }

  /** The strategy, answering other content than it stored. */
  private static StorageStrategy corrupting(final StorageStrategy target) {
    return proxy(
        target,
        (name, args) ->
            "get".equals(name)
                ? Optional.of(Optional.<Resource>of(new ByteArrayResource("other".getBytes(UTF_8))))
                : Optional.empty());
  }

  /** The strategy, failing every write as an unreachable storage. */
  private static StorageStrategy unreachable(final StorageStrategy target) {
    return proxy(
        target,
        (name, args) -> {
          if ("write".equals(name)) {
            throw new StorageUnavailableException("down", new IOException("refused"));
          }
          return Optional.empty();
        });
  }

  @FunctionalInterface
  private interface Interception {
    /** An answer to use instead of the target's, or empty to call the target. */
    Optional<Object> answer(String method, Object[] args);
  }

  private static StorageStrategy proxy(final StorageStrategy target, final Interception override) {
    return (StorageStrategy)
        Proxy.newProxyInstance(
            StorageStrategy.class.getClassLoader(),
            new Class<?>[] {StorageStrategy.class},
            (p, method, args) -> {
              final var answer = override.answer(method.getName(), args);

              if (answer.isPresent()) {
                return answer.get();
              }

              try {
                return method.invoke(target, args);
              } catch (final InvocationTargetException e) {
                throw e.getCause();
              }
            });
  }

  /** Keys in memory, one per repository. */
  private static final class MemoryKeys extends AbstractRepoKeyProvider {

    private static final SecureRandom RANDOM = new SecureRandom();

    private final Map<UUID, RepoKey> byRepo = new ConcurrentHashMap<>();
    private final Map<UUID, RepoKey> byId = new ConcurrentHashMap<>();

    @Override
    protected Optional<RepoKey> findCurrentKey(final UUID repoId) {
      return Optional.ofNullable(this.byRepo.get(repoId));
    }

    @Override
    protected Optional<RepoKey> findKey(final UUID keyId) {
      return Optional.ofNullable(this.byId.get(keyId));
    }

    @Override
    protected RepoKey createKey(final UUID repoId) {
      final var bytes = new byte[RepoKey.KEY_LENGTH];
      RANDOM.nextBytes(bytes);
      final var key = new RepoKey(UUID.randomUUID(), bytes);
      this.byRepo.put(repoId, key);
      this.byId.put(key.keyId(), key);
      return key;
    }
  }
}
