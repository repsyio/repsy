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
package io.repsy.libs.storage.gateway.filesystem.services;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.repsy.libs.storage.core.dtos.StoragePath;
import io.repsy.libs.storage.core.dtos.TrashCleanupResult;
import io.repsy.libs.storage.core.exceptions.InvalidStoragePathException;
import io.repsy.libs.storage.core.services.StorageStrategy;
import java.io.IOException;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** RPS-2979: the file system strategy moves and erases objects without its trash. */
@DisplayName("FileSystemStorageStrategy.move and erase")
class FileSystemStorageStrategyMoveTest {

  @TempDir Path tempDir;

  private Path storage;
  private Path trash;
  private FileSystemStorageStrategy strategy;

  @BeforeEach
  void setUp() {
    this.storage = this.tempDir.resolve("storage");
    this.trash = this.tempDir.resolve("trash");
    this.strategy =
        new FileSystemStorageStrategy(
            this.storage.toString(), this.trash.toString(), Duration.ofDays(7));
  }

  private Path file(final String relative, final String content) throws IOException {
    final var file = this.storage.resolve(relative);
    Files.createDirectories(file.getParent());
    Files.writeString(file, content);
    return file;
  }

  /** A strategy that implements none of the contract: its default methods answer for it. */
  private static StorageStrategy onlyDefaultMethods() {
    final InvocationHandler defaults =
        (proxy, method, args) -> {
          if (!method.isDefault()) {
            throw new AssertionError(method.getName() + " is not a default method");
          }
          return InvocationHandler.invokeDefault(proxy, method, args);
        };

    return (StorageStrategy)
        Proxy.newProxyInstance(
            StorageStrategy.class.getClassLoader(),
            new Class<?>[] {StorageStrategy.class},
            defaults);
  }

  @Test
  @DisplayName("moves and erases, which a strategy does not unless it says so")
  void canMoveAndErase() {
    final StorageStrategy plain = onlyDefaultMethods();

    assertThat(this.strategy.canMoveAndErase()).isTrue();
    assertThat(plain.canMoveAndErase()).isFalse();
    assertThatThrownBy(() -> plain.move(StoragePath.ofPath("a"), StoragePath.ofPath("b")))
        .isInstanceOf(UnsupportedOperationException.class)
        .hasMessageContaining("a to b");
    assertThatThrownBy(() -> plain.erase(StoragePath.ofPath("a")))
        .isInstanceOf(UnsupportedOperationException.class);
  }

  @Test
  @DisplayName("moves a file, replacing the target, and a directory into a new place")
  void movesFilesAndDirectories() throws IOException {
    this.file("a/x.txt", "x");
    this.file("b/x.txt", "old");
    this.file("d/1/one.txt", "1");

    this.strategy.move(StoragePath.ofPath("a/x.txt"), StoragePath.ofPath("b/x.txt"));
    this.strategy.move(StoragePath.ofPath("d"), StoragePath.ofPath("e/f"));

    assertThat(this.storage.resolve("b/x.txt")).hasContent("x");
    assertThat(this.storage.resolve("a/x.txt")).doesNotExist();
    assertThat(this.storage.resolve("e/f/1/one.txt")).hasContent("1");
    assertThat(this.storage.resolve("d")).doesNotExist();
    assertThat(this.trash).doesNotExist();
  }

  @Test
  @DisplayName("merges a directory into one that exists, and moves nothing from nowhere")
  void mergesDirectories() throws IOException {
    this.file("from/1/one.txt", "new one");
    this.file("from/two.txt", "two");
    this.file("to/1/one.txt", "old one");
    this.file("to/three.txt", "three");

    this.strategy.move(StoragePath.ofPath("from"), StoragePath.ofPath("to"));
    this.strategy.move(StoragePath.ofPath("nothing"), StoragePath.ofPath("to"));

    assertThat(this.storage.resolve("to/1/one.txt")).hasContent("new one");
    assertThat(this.storage.resolve("to/two.txt")).hasContent("two");
    assertThat(this.storage.resolve("to/three.txt")).hasContent("three");
    assertThat(this.storage.resolve("from")).doesNotExist();
  }

  @Test
  @DisplayName("erases a file or a tree for good and answers what it removed")
  void erases() throws IOException {
    this.file("t/a.txt", "abc");
    this.file("t/s/b.txt", "de");
    this.file("f.txt", "f");

    assertThat(this.strategy.erase(StoragePath.ofPath("f.txt")))
        .isEqualTo(new TrashCleanupResult(0, 1, 1));
    assertThat(this.strategy.erase(StoragePath.ofPath("t")))
        .isEqualTo(new TrashCleanupResult(2, 2, 5));
    assertThat(this.strategy.erase(StoragePath.ofPath("t"))).isEqualTo(TrashCleanupResult.EMPTY);
    assertThat(this.storage.resolve("t")).doesNotExist();
    assertThat(this.trash).doesNotExist();
  }

  @Test
  @DisplayName("refuses to erase the whole storage")
  void refusesTheRoot() {
    assertThatThrownBy(() -> this.strategy.erase(StoragePath.of()))
        .isInstanceOf(InvalidStoragePathException.class);
  }
}
