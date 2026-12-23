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

import io.repsy.libs.storage.core.dtos.StorageItemInfo;
import io.repsy.libs.storage.core.dtos.StoragePath;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * RPS-2970: the walk visits the files in the order of their paths, so a cursor (the last path
 * handled) is enough to take it up; the directories before the cursor are not listed again.
 */
@DisplayName("Storage tree walk")
class StorageTreeWalkTest {

  private static final UUID REPO = UUID.fromString("00000000-0000-0000-0000-000000000001");

  /** The tree: a directory listing per relative directory path, unsorted, with ".." entries. */
  private static final Map<String, List<StorageItemInfo>> TREE =
      Map.of(
          "",
          List.of(file("z.txt"), dir("b"), file("a-b"), dir("a"), dir("..")),
          "a/",
          List.of(file("2"), file("1"), dir("x")),
          "a/x/",
          List.of(file("deep")),
          "b/",
          List.of(file("only")));

  private static StorageItemInfo file(final String name) {
    return StorageItemInfo.builder().name(name).size(1L).directory(false).build();
  }

  private static StorageItemInfo dir(final String name) {
    return StorageItemInfo.builder().name(name + "/").directory(true).build();
  }

  private static List<StorageItemInfo> list(
      final StoragePath directory, final List<String> listed) {
    final var relative = directory.getRelativePath().getPath();
    listed.add(relative);
    return TREE.getOrDefault(relative, List.of());
  }

  private static List<String> walk(final String after, final List<String> listed) {
    final var visited = new ArrayList<String>();
    StorageTreeWalk.walk(
        StoragePath.of(REPO, ""),
        directory -> list(directory, listed),
        after,
        () -> false,
        (path, item) -> visited.add(path.getRelativePath().getPath()));
    return visited;
  }

  @Test
  @DisplayName("visits the files depth first in the order of their paths")
  void visitsInPathOrder() {
    final var visited = walk(null, new ArrayList<>());

    assertThat(visited).containsExactly("a-b", "a/1", "a/2", "a/x/deep", "b/only", "z.txt");
    assertThat(visited.stream().map(p -> REPO + "/" + p).toList()).isSorted();
  }

  @Test
  @DisplayName("goes on after the cursor without listing the directories before it")
  void goesOnAfterTheCursor() {
    final var listed = new ArrayList<String>();

    final var visited = walk(REPO + "/a/x/deep", listed);

    assertThat(visited).containsExactly("b/only", "z.txt");
    assertThat(listed).containsExactly("", "a/", "a/x/", "b/");

    final var afterA = new ArrayList<String>();
    assertThat(walk(REPO + "/a/2", afterA)).containsExactly("a/x/deep", "b/only", "z.txt");

    final var afterB = new ArrayList<String>();
    assertThat(walk(REPO + "/b/only", afterB)).containsExactly("z.txt");
    assertThat(afterB).containsExactly("", "b/");
  }

  @Test
  @DisplayName("tells the visitor each directory it lists and stops when asked")
  void reportsDirectoriesAndStops() {
    final var directories = new ArrayList<String>();
    final var files = new AtomicInteger();

    StorageTreeWalk.walk(
        StoragePath.of(REPO, ""),
        directory -> list(directory, new ArrayList<>()),
        null,
        () -> files.get() >= 2,
        new StorageTreeWalk.Visitor() {
          @Override
          public void directory(final StoragePath directory, final List<StorageItemInfo> entries) {
            directories.add(directory.getRelativePath().getPath() + ":" + entries.size());
          }

          @Override
          public void file(final StoragePath path, final StorageItemInfo item) {
            files.incrementAndGet();
          }
        });

    assertThat(files).hasValue(2);
    assertThat(directories).containsExactly(":4", "a/:3");
  }

  @Test
  @DisplayName("names the children of a direct path and of a repository")
  void childPaths() {
    assertThat(StorageTreeWalk.child(StoragePath.ofPath("sbom/x"), "f", false).getPath())
        .isEqualTo("sbom/x/f");
    assertThat(StorageTreeWalk.child(StoragePath.ofPath(""), "d", true).getPath()).isEqualTo("d/");
    assertThat(StorageTreeWalk.child(StoragePath.of(REPO, "a/"), "f", false).getPath())
        .isEqualTo(REPO + "/a/f");
  }
}
